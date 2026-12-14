package io.contek.invoker.deribit.starbase.orderentry;

import static io.contek.invoker.deribit.starbase.testutil.TestAssertions.assertEquals;
import static io.contek.invoker.deribit.starbase.testutil.TestAssertions.assertFalse;
import static io.contek.invoker.deribit.starbase.testutil.TestAssertions.assertThrows;
import static io.contek.invoker.deribit.starbase.testutil.TestAssertions.assertTrue;

import io.contek.invoker.deribit.starbase.channel.StarbaseLiquidationFillChannel;
import io.contek.invoker.deribit.starbase.channel.StarbasePositionMoveChannel;
import io.contek.invoker.deribit.starbase.codec.common.Decimal72Codec;
import io.contek.invoker.deribit.starbase.codec.common.TcpHeaderCodec;
import io.contek.invoker.deribit.starbase.codec.orderentry.HeartbeatCodec;
import io.contek.invoker.deribit.starbase.codec.orderentry.AmendOrderRequestDecoder;
import io.contek.invoker.deribit.starbase.codec.orderentry.CancelOrderByIdRequestDecoder;
import io.contek.invoker.deribit.starbase.codec.orderentry.CancelOrderRequestDecoder;
import io.contek.invoker.deribit.starbase.codec.orderentry.LoggedOutCodec;
import io.contek.invoker.deribit.starbase.codec.orderentry.LogonConfirmationCodec;
import io.contek.invoker.deribit.starbase.codec.orderentry.LogonDecoder;
import io.contek.invoker.deribit.starbase.codec.orderentry.MassCancelRequestDecoder;
import io.contek.invoker.deribit.starbase.codec.orderentry.NewOrderRequestDecoder;
import io.contek.invoker.deribit.starbase.codec.orderentry.NewOrderRequestEncoder;
import io.contek.invoker.deribit.starbase.codec.orderentry.OrderFilledDecoder;
import io.contek.invoker.deribit.starbase.codec.orderentry.OrderFillsContinuedDecoder;
import io.contek.invoker.deribit.starbase.codec.orderentry.PositionMovedDecoder;
import io.contek.invoker.deribit.starbase.codec.orderentry.ResendRequestCodec;
import io.contek.invoker.deribit.starbase.codec.orderentry.TestRequestCodec;
import io.contek.invoker.deribit.starbase.common.GatewaySide;
import io.contek.invoker.deribit.starbase.common.IoPolicy;
import io.contek.invoker.deribit.starbase.common.NanoClock;
import io.contek.invoker.deribit.starbase.common.ProductGroup;
import io.contek.invoker.deribit.starbase.common.StarbaseCredentials;
import io.contek.invoker.deribit.starbase.orderentry.connection.OrderEntryDuplexTransport;
import io.contek.invoker.deribit.starbase.orderentry.connection.ReconnectReadiness;
import io.contek.invoker.deribit.starbase.orderentry.state.ClientOrderIdMap;
import io.contek.invoker.deribit.starbase.orderentry.state.LocalOrderStateStore;
import io.contek.invoker.deribit.starbase.orderentry.state.OrderStateReconciliation;
import io.contek.invoker.deribit.starbase.rest.OpenOrderRecoveryCache;
import io.contek.invoker.deribit.starbase.rest.StarbaseOpenOrder;
import io.contek.invoker.deribit.starbase.rest.StarbaseOrderSide;
import io.contek.invoker.deribit.starbase.rest.StarbaseRestOrderState;
import io.contek.invoker.deribit.starbase.rest.StarbaseRestOrderType;
import io.contek.invoker.deribit.starbase.rest.StarbaseTimeInForce;
import com.sun.management.ThreadMXBean;
import java.math.BigDecimal;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.concurrent.atomic.AtomicInteger;

public final class StarbaseOrderEntryAssemblyTest {

  public void testPairedLifecycleAuthenticatesReconcilesAndRoutesOneNewOrderExactlyOnce()
      throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    long[] orderEvent = new long[3];
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB)) {
      assertFalse(api.isConnected(GatewaySide.A));
      assertEquals(ReconnectReadiness.STATE_NEW, api.sessionState(GatewaySide.A));
      assertEquals(
          OrderStateReconciliation.RESULT_NONE,
          api.reconciliationResult(GatewaySide.A));
      assertFalse(api.isReferenceDataReady());
      api.getOrderEventsChannel()
          .addListener(
              (key, value, timestamp) -> {
                orderEvent[0] = key;
                orderEvent[1] = value;
                orderEvent[2] = timestamp;
              });
      api.setReferenceDataReady(true);
      assertTrue(api.isReferenceDataReady());
      api.start();

      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      assertLogon(sideA.outboundFrame(0));
      assertLogon(sideB.outboundFrame(0));
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));

      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));
      assertTrue(api.isConnected(GatewaySide.A));
      assertTrue(api.isAuthenticated(GatewaySide.A));
      assertTrue(api.isAuthenticated(GatewaySide.B));
      assertEquals(ReconnectReadiness.STATE_READY, api.sessionState(GatewaySide.A));
      assertEquals(
          OrderStateReconciliation.RESULT_MATCHED,
          api.reconciliationResult(GatewaySide.A));
      api.setReferenceDataReady(false);
      assertFalse(api.isReady());
      api.setReferenceDataReady(true);
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));
      long correlationId =
          api.newLimit(101, 501, 25_000_000_000L, 10, -2, true, 0, 0, 1, 0, 0, 0);

      await(() -> sideA.outboundCount() == 2);
      assertEquals(1, sideB.outboundCount());
      ByteBuffer request = sideA.outboundFrame(1);
      NewOrderRequestDecoder.validate(request, 0);
      assertEquals(101L, NewOrderRequestDecoder.clientOrderId(request, 0));
      assertEquals(correlationId, NewOrderRequestDecoder.correlationId(request, 0));
      assertEquals(LocalOrderStateStore.STATE_PENDING, api.orderStateByClientOrderId(101));

      sideA.enqueue(newOrderResponse(2, 2, 101, correlationId, 9001, 501, 10, 0));
      await(
          () ->
              api.orderStateByOrderId(9001) == LocalOrderStateStore.STATE_OPEN
                  && orderEvent[0] == 101);
      assertEquals(101L, orderEvent[0]);
      assertEquals(9001L, orderEvent[1]);
      assertEquals(12_345L, orderEvent[2]);
      assertEquals(10L, api.remainingQuantity(9001));
    }
    assertTrue(sideA.isClosed());
    assertTrue(sideB.isClosed());
  }

  public void testStringClientIdsAndSignedExchangeOrderIdCancelStayExact() throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB)) {
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));

      assertThrows(
          IllegalArgumentException.class,
          () -> api.newLimit("invalid.id", 501, 25_000_000_000L, 10, -2, true, 0, 0, 1, 0, 0, 0));
      assertThrows(
          IllegalArgumentException.class,
          () -> api.amend("invalid.id", 501, 25_000_000_000L, 10, -2, true, 0, 0));
      assertThrows(IllegalArgumentException.class, () -> api.cancel("invalid.id", 501));

      String externalClientOrderId = "1-ab-BTC-PERPETUAL";
      long numericClientOrderId = new ClientOrderIdMap().map(externalClientOrderId);
      long newCorrelation =
          api.newMarket(externalClientOrderId, 501, 10, -2, true, 0, 0, 1, 0, 0, 0);
      await(() -> sideA.outboundCount() == 2);
      assertEquals(
          numericClientOrderId,
          NewOrderRequestDecoder.clientOrderId(sideA.outboundFrame(1), 0));

      long signedOrderId = Long.MIN_VALUE + 7;
      sideA.enqueue(
          newOrderResponse(
              2, 2, numericClientOrderId, newCorrelation, signedOrderId, 501, 10, 0));
      await(() -> api.orderStateByOrderId(signedOrderId) == LocalOrderStateStore.STATE_OPEN);

      long cancelCorrelation = api.cancelByOrderId(signedOrderId);
      await(() -> sideA.outboundCount() == 3);
      ByteBuffer request = sideA.outboundFrame(2);
      CancelOrderByIdRequestDecoder.validate(request, 0);
      assertEquals(signedOrderId, CancelOrderByIdRequestDecoder.orderId(request, 0));
      assertEquals(cancelCorrelation, CancelOrderByIdRequestDecoder.correlationId(request, 0));
      assertEquals(501L, CancelOrderByIdRequestDecoder.instrumentId(request, 0));

      sideA.enqueue(
          cancelOrderResponse(
              3,
              3,
              numericClientOrderId,
              cancelCorrelation,
              signedOrderId,
              501,
              10,
              0));
      await(
          () ->
              api.orderStateByOrderId(signedOrderId)
                  == LocalOrderStateStore.STATE_CANCELED);
    }
  }

  public void testSequenceGapClosesReadinessAndRequestsExactResendBeforeRecovery()
      throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB)) {
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(api::isReady);

      sideA.enqueue(heartbeat(3, 1, false));
      await(() -> sideA.outboundCount() == 2);
      assertFalse(api.isReady());
      ByteBuffer resendRequest = sideA.outboundFrame(1);
      ResendRequestCodec.validate(resendRequest, 0);
      assertEquals(2L, ResendRequestCodec.fromSequenceNumber(resendRequest, 0));
      assertEquals(0L, ResendRequestCodec.toSequenceNumber(resendRequest, 0));

      sideA.enqueue(heartbeat(2, 2, true));
      sideA.enqueue(heartbeat(3, 2, true));
      await(api::isReady);
    }
  }

  public void testDisconnectClosesPeerRoutingUntilAFreshExactSnapshotRestoresIt()
      throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport firstA = new ScriptedTransport();
    ScriptedTransport secondA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    ScriptedTransportFactory transports =
        new ScriptedTransportFactory(firstA, secondA, sideB);
    AtomicInteger loads = new AtomicInteger();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock,
            OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL,
            () -> loads.incrementAndGet() == 1 ? List.of() : List.of(openOrder(9_001)));
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            new StarbaseOrderEntryApi(
                context(clock, GatewaySide.A),
                credentialsA,
                context(clock, GatewaySide.B),
                credentialsB,
                recovery,
                transports)) {
      api.setReferenceDataReady(true);
      api.start();
      await(() -> firstA.outboundCount() == 1 && sideB.outboundCount() == 1);
      firstA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));
      long correlationId =
          api.newLimit(101, 501, 25_000_000_000L, 10, -2, true, 0, 0, 1, 0, 0, 0);
      await(() -> firstA.outboundCount() == 2);
      firstA.enqueue(newOrderResponse(2, 2, 101, correlationId, 9_001, 501, 10, 0));
      await(() -> api.orderStateByOrderId(9_001) == LocalOrderStateStore.STATE_OPEN);

      firstA.endInput();
      await(() -> !api.isReady());
      assertEquals(1, loads.get());

      clock.now = Duration.ofMinutes(1).toNanos();
      await(() -> secondA.outboundCount() == 1);
      ByteBuffer reconnectLogon = secondA.outboundFrame(0);
      LogonDecoder.validate(reconnectLogon, 0);
      assertEquals(0, LogonDecoder.resetSequenceNumber(reconnectLogon, 0));
      assertEquals(3L, TcpHeaderCodec.sequenceNumber(reconnectLogon, 0));
      assertEquals(2L, TcpHeaderCodec.lastProcessedSequenceNumber(reconnectLogon, 0));
      await(() -> api.isReady(GatewaySide.B));
      assertEquals(2, loads.get());
      int beforePeerOrder = sideB.outboundTemplateCount(100);
      api.newMarket(102, 501, 5, -2, true, 0, 0, -1, 0, 0, 0);
      await(() -> sideB.outboundTemplateCount(100) == beforePeerOrder + 1);
    }
  }

  public void testPostAuthSequenceResetDisconnectsResetsOnlyAffectedSideAndAllowsPostResetOrders()
      throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport firstA = new ScriptedTransport();
    ScriptedTransport secondA = new ScriptedTransport();
    ScriptedTransport thirdA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    ScriptedTransportFactory transports =
        ScriptedTransportFactory.forSideA(sideB, firstA, secondA, thirdA);
    AtomicInteger loads = new AtomicInteger();
    AtomicInteger openOrderPresent = new AtomicInteger(0);
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock,
            OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL,
            () -> {
              loads.incrementAndGet();
              return openOrderPresent.get() == 1 ? List.of(openOrder(9_001)) : List.of();
            });
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            new StarbaseOrderEntryApi(
                context(clock, GatewaySide.A),
                credentialsA,
                context(clock, GatewaySide.B),
                credentialsB,
                recovery,
                transports)) {
      api.setReferenceDataReady(true);
      api.start();
      await(() -> firstA.outboundCount() == 1 && sideB.outboundCount() == 1);
      firstA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));

      // Advance side B inbound sequence to 2 and place a surviving GTC order on side A at seq 2.
      sideB.enqueue(heartbeat(2, 1, false));
      long correlationId =
          api.newLimit(101, 501, 25_000_000_000L, 10, -2, true, 0, 0, 1, 0, 0, 0);
      await(() -> firstA.outboundCount() == 2);
      firstA.enqueue(newOrderResponse(2, 2, 101, correlationId, 9_001, 501, 10, 0));
      await(() -> api.orderStateByOrderId(9_001) == LocalOrderStateStore.STATE_OPEN);
      openOrderPresent.set(1);

      // Weekly Saturday reset on side A: LoggedOut("SEQUENCE_RESET").
      firstA.enqueue(loggedOut(3, 2, "SEQUENCE_RESET"));
      await(
          () ->
              !api.isReady()
                  && api.sessionState(GatewaySide.A) == ReconnectReadiness.STATE_DISCONNECTED);

      clock.now = Duration.ofMinutes(1).toNanos();
      await(() -> secondA.outboundCount() == 1);
      ByteBuffer resetLogon = secondA.outboundFrame(0);
      LogonDecoder.validate(resetLogon, 0);
      assertEquals(1, LogonDecoder.resetSequenceNumber(resetLogon, 0));
      assertEquals(1L, TcpHeaderCodec.sequenceNumber(resetLogon, 0));
      assertEquals(0L, TcpHeaderCodec.lastProcessedSequenceNumber(resetLogon, 0));

      secondA.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));

      // Side B kept its pre-reset sequence domain intact (accepts seq 3).
      sideB.enqueue(heartbeat(3, 1, false));
      await(() -> sideB.readInvocationCount() >= 4);
      assertTrue(api.isReady(GatewaySide.B));

      // Surviving GTC order 9_001 can still be canceled on side A even though post-reset seq 2
      // is <= pre-reset placement seq 2.
      long cancelCorrelation = api.cancel(101, 501);
      await(() -> secondA.outboundCount() == 2);
      assertEquals(2L, TcpHeaderCodec.sequenceNumber(secondA.outboundFrame(1), 0));
      secondA.enqueue(cancelOrderResponse(2, 2, 101, cancelCorrelation, 9_001, 501, 10, 0));
      await(() -> api.orderStateByOrderId(9_001) == LocalOrderStateStore.STATE_CANCELED);
      openOrderPresent.set(0);

      // Subsequent ordinary disconnect on side A must NOT send resetSeqNum=1 again.
      secondA.endInput();
      await(
          () ->
              !api.isReady()
                  && api.sessionState(GatewaySide.A) == ReconnectReadiness.STATE_DISCONNECTED);
      clock.now = Duration.ofMinutes(2).toNanos();
      await(() -> thirdA.outboundCount() == 1);
      ByteBuffer resumeLogon = thirdA.outboundFrame(0);
      LogonDecoder.validate(resumeLogon, 0);
      assertEquals(0, LogonDecoder.resetSequenceNumber(resumeLogon, 0));
      assertEquals(3L, TcpHeaderCodec.sequenceNumber(resumeLogon, 0));
      assertEquals(2L, TcpHeaderCodec.lastProcessedSequenceNumber(resumeLogon, 0));
    }
  }

  public void testPreAuthSequenceResetTriggersResetWhileOrdinaryLoggedOutContinuesSequences()
      throws Exception {
    // 1. Pre-auth LoggedOut("SEQUENCE_RESET") with post-reset seq 1 / ack 0 during reconnect.
    MutableClock clock = new MutableClock();
    ScriptedTransport firstA = new ScriptedTransport();
    ScriptedTransport secondA = new ScriptedTransport();
    ScriptedTransport thirdA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    ScriptedTransportFactory transports =
        ScriptedTransportFactory.forSideA(sideB, firstA, secondA, thirdA);
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            new StarbaseOrderEntryApi(
                context(clock, GatewaySide.A),
                credentialsA,
                context(clock, GatewaySide.B),
                credentialsB,
                recovery,
                transports)) {
      api.setReferenceDataReady(true);
      api.start();
      await(() -> firstA.outboundCount() == 1 && sideB.outboundCount() == 1);
      firstA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));

      // Ordinary disconnect, then reconnect with resetSeqNum=0 while gateway has reset.
      firstA.endInput();
      await(
          () ->
              !api.isReady()
                  && api.sessionState(GatewaySide.A) == ReconnectReadiness.STATE_DISCONNECTED);
      clock.now = Duration.ofMinutes(1).toNanos();
      await(() -> secondA.outboundCount() == 1);
      assertEquals(0, LogonDecoder.resetSequenceNumber(secondA.outboundFrame(0), 0));
      assertEquals(2L, TcpHeaderCodec.sequenceNumber(secondA.outboundFrame(0), 0));

      secondA.enqueue(loggedOut(1, 0, "SEQUENCE_RESET"));
      await(() -> api.sessionState(GatewaySide.A) == ReconnectReadiness.STATE_DISCONNECTED);

      // Keep side B active past the 1-minute recovery refresh interval, then advance to 2 minutes.
      sideB.enqueue(heartbeat(2, 1, false));
      await(() -> sideB.readInvocationCount() >= 3);
      clock.now = Duration.ofMinutes(2).toNanos();
      await(() -> thirdA.outboundCount() == 1);
      ByteBuffer resetLogon = thirdA.outboundFrame(0);
      LogonDecoder.validate(resetLogon, 0);
      assertEquals(1, LogonDecoder.resetSequenceNumber(resetLogon, 0));
      assertEquals(1L, TcpHeaderCodec.sequenceNumber(resetLogon, 0));
      assertEquals(0L, TcpHeaderCodec.lastProcessedSequenceNumber(resetLogon, 0));
      thirdA.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));
    }

    // 2. Ordinary post-auth LoggedOut("maintenance") does NOT reset sequences.
    MutableClock clock2 = new MutableClock();
    ScriptedTransport maintFirstA = new ScriptedTransport();
    ScriptedTransport maintSecondA = new ScriptedTransport();
    ScriptedTransport maintSideB = new ScriptedTransport();
    ScriptedTransportFactory maintTransports =
        ScriptedTransportFactory.forSideA(maintSideB, maintFirstA, maintSecondA);
    OpenOrderRecoveryCache recovery2 =
        new OpenOrderRecoveryCache(
            clock2, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            new StarbaseOrderEntryApi(
                context(clock2, GatewaySide.A),
                credentialsA,
                context(clock2, GatewaySide.B),
                credentialsB,
                recovery2,
                maintTransports)) {
      api.setReferenceDataReady(true);
      api.start();
      await(() -> maintFirstA.outboundCount() == 1 && maintSideB.outboundCount() == 1);
      maintFirstA.enqueue(logonConfirmation(1, 1));
      maintSideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));

      maintFirstA.enqueue(loggedOut(2, 1, "maintenance"));
      await(
          () ->
              !api.isReady()
                  && api.sessionState(GatewaySide.A) == ReconnectReadiness.STATE_DISCONNECTED);
      clock2.now = Duration.ofMinutes(1).toNanos();
      await(() -> maintSecondA.outboundCount() == 1);
      ByteBuffer resumeLogon = maintSecondA.outboundFrame(0);
      LogonDecoder.validate(resumeLogon, 0);
      assertEquals(0, LogonDecoder.resetSequenceNumber(resumeLogon, 0));
      assertEquals(2L, TcpHeaderCodec.sequenceNumber(resumeLogon, 0));
      assertEquals(2L, TcpHeaderCodec.lastProcessedSequenceNumber(resumeLogon, 0));
    }
  }

  public void testFailedRestOnlyAndDuplicateSnapshotsKeepPublicReadinessClosed()
      throws Exception {
    assertSnapshotNeverReady(() -> { throw new IllegalStateException("REST unavailable"); });
    assertSnapshotNeverReady(() -> List.of(openOrder(7_001)));
    assertSnapshotNeverReady(() -> List.of(openOrder(7_001), openOrder(7_001)));
  }

  public void testFillAmendCancelAndMassCancelStayOnTheOriginSession() throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    long[] fillEvent = new long[2];
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB)) {
      api.getFillsChannel()
          .addListener(
              (key, value, timestamp) -> {
                fillEvent[0] = key;
                fillEvent[1] = value;
              });
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));

      long newCorrelation =
          api.newLimit(101, 501, 25_000_000_000L, 10, -2, true, 0, 0, 1, 0, 0, 0);
      await(() -> sideA.outboundCount() == 2);
      sideA.enqueue(newOrderResponse(2, 2, 101, newCorrelation, 9_001, 501, 10, 0));
      await(() -> api.orderStateByOrderId(9_001) == LocalOrderStateStore.STATE_OPEN);

      sideA.enqueue(orderFilled(3, 2, 101, 9_001, 501, 8_001, 3, 3));
      await(() -> api.remainingQuantity(9_001) == 7 && fillEvent[0] == 9_001);
      assertEquals(LocalOrderStateStore.STATE_PARTIALLY_FILLED, api.orderStateByOrderId(9_001));
      assertEquals(9_001L, fillEvent[0]);
      assertEquals(8_001L, fillEvent[1]);
      sideA.enqueue(orderFilled(4, 2, 101, 9_001, 501, 8_001, 3, 3));
      await(() -> api.isReady(GatewaySide.A));
      assertEquals(7L, api.remainingQuantity(9_001));

      long amendCorrelation = api.amend(101, 501, 26_000_000_000L, 12, -2, true, 0, 0);
      await(() -> sideA.outboundCount() == 3);
      AmendOrderRequestDecoder.validate(sideA.outboundFrame(2), 0);
      assertEquals(amendCorrelation, AmendOrderRequestDecoder.correlationId(sideA.outboundFrame(2), 0));
      sideA.enqueue(
          amendOrderResponse(
              5, 3, 101, amendCorrelation, 9_001, 501, 12, 5, 8_002, 2));
      await(() -> api.remainingQuantity(9_001) == 7 && fillEvent[1] == 8_002);

      long cancelCorrelation = api.cancel(101, 501);
      await(() -> sideA.outboundCount() == 4);
      CancelOrderRequestDecoder.validate(sideA.outboundFrame(3), 0);
      assertEquals(cancelCorrelation, CancelOrderRequestDecoder.correlationId(sideA.outboundFrame(3), 0));
      sideA.enqueue(cancelOrderResponse(6, 4, 101, cancelCorrelation, 9_001, 501, 12, 5));
      await(() -> api.orderStateByOrderId(9_001) == LocalOrderStateStore.STATE_CANCELED);

      long massCorrelation = api.massCancel(Long.MIN_VALUE, 501, 0, 0);
      await(() -> sideA.outboundCount() == 5);
      MassCancelRequestDecoder.validate(sideA.outboundFrame(4), 0);
      assertEquals(massCorrelation, MassCancelRequestDecoder.correlationId(sideA.outboundFrame(4), 0));
      sideA.enqueue(massCancelResponse(7, 5, massCorrelation, 1));
      await(() -> api.correlationState(massCorrelation) == 2);
      assertEquals(1, sideB.outboundCount());
    }
  }

  public void testImmediateTerminalFillAndQueuedPlacedCancellationLifecycle()
      throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB)) {
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));

      long filledCorrelation =
          api.newMarket(201, 501, 10, -2, true, 0, 0, 1, 0, 0, 0);
      await(() -> sideA.outboundCount() == 2);
      sideA.enqueue(
          newOrderResponseOutcome(
              2, 2, 201, filledCorrelation, 9_101, 501, 10, 2, 8_101, 10));
      await(() -> api.orderStateByOrderId(9_101) == LocalOrderStateStore.STATE_FILLED);
      assertEquals(0L, api.remainingQuantity(9_101));

      long queuedCorrelation =
          api.newLimit(202, 501, 26_000_000_000L, 12, -2, true, 0, 0, -1, 0, 0, 0);
      await(() -> sideA.outboundCount() == 3);
      sideA.enqueue(
          newOrderResponseOutcome(
              3, 3, 202, queuedCorrelation, 9_102, 501, 12, 4, 0, 0));
      await(() -> api.orderStateByOrderId(9_102) == LocalOrderStateStore.STATE_QUEUED);
      long speedBumpedAmend = api.amend(202, 501, 25_000_000_000L, 12, -2, true, 0, 0);
      await(() -> sideA.outboundCount() == 4);
      sideA.enqueue(amendReject(4, 4, 202, speedBumpedAmend, 9_102, 501, 34));
      await(() -> api.correlationState(speedBumpedAmend) == 2);
      assertEquals(34, api.correlationResultCode(speedBumpedAmend));
      assertEquals(LocalOrderStateStore.STATE_QUEUED, api.orderStateByOrderId(9_102));
      sideA.enqueue(orderPlaced(5, 4, 202, queuedCorrelation, 9_102, 501, 12));
      await(() -> api.orderStateByOrderId(9_102) == LocalOrderStateStore.STATE_OPEN);
      sideA.enqueue(ordersCanceled(6, 4, 202, 9_102, 501, 0));
      await(() -> api.orderStateByOrderId(9_102) == LocalOrderStateStore.STATE_CANCELED);
      assertTrue(api.isReady(GatewaySide.A));
    }
  }

  public void testVersionTwentyFourMultiPartNewOrderAmendAndOrderPlacedContinuationsReconcileExactFills()
      throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    AtomicInteger orderEventsCount = new AtomicInteger();
    AtomicInteger fillEventsCount = new AtomicInteger();
    long[] lastOrderEvent = new long[3];
    long[] lastFill = new long[2];
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB)) {
      api.getOrderEventsChannel()
          .addListener(
              (key, value, ts) -> {
                lastOrderEvent[0] = key;
                lastOrderEvent[1] = value;
                lastOrderEvent[2] = ts;
                orderEventsCount.incrementAndGet();
              });
      api.getFillsChannel()
          .addListener(
              (orderId, matchId, ts) -> {
                lastFill[0] = orderId;
                lastFill[1] = matchId;
                fillEventsCount.incrementAndGet();
              });
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));

      // 1. 3-part NewOrderResponse (v24, totalFilled=10, status=FILLED split 3 + 4 + 3).
      long newCorr = api.newMarket(601, 501, 10, -2, true, 0, 0, 1, 0, 0, 0);
      await(() -> sideA.outboundCount() == 2);
      int marketFlags = NewOrderRequestEncoder.MARKET_LIMIT;
      sideA.enqueue(
          newOrderResponseV24(2, 2, 12_345, 601, newCorr, 9_601, 501, 10, 10, 2, marketFlags, 0, 8_601, 3));
      await(() -> fillEventsCount.get() == 1);
      assertEquals(1, api.correlationState(newCorr)); // still PENDING until isLastMessage=1
      assertEquals(0, orderEventsCount.get());

      sideA.enqueue(orderFillsContinued(3, 2, 12_345, 601, newCorr, 9_601, 501, 0, 8_602, 4));
      await(() -> fillEventsCount.get() == 2);
      assertEquals(1, api.correlationState(newCorr));
      assertEquals(0, orderEventsCount.get());

      sideA.enqueue(orderFillsContinued(4, 2, 12_345, 601, newCorr, 9_601, 501, 1, 8_603, 3));
      await(() -> orderEventsCount.get() == 1 && fillEventsCount.get() == 3);
      assertEquals(2, api.correlationState(newCorr));
      assertEquals(LocalOrderStateStore.STATE_FILLED, api.orderStateByOrderId(9_601));
      assertEquals(0L, api.remainingQuantity(9_601));
      assertEquals(8_603L, lastFill[1]);

      // 2. 2-part AmendOrderResponse (v24, open qty 10 -> amend to 15, immediate fill 7 split 4 + 3).
      long openCorr = api.newLimit(602, 501, 25_000_000_000L, 10, -2, true, 0, 0, 1, 0, 0, 0);
      await(() -> sideA.outboundCount() == 3);
      sideA.enqueue(newOrderResponseV24(5, 3, 13_000, 602, openCorr, 9_602, 501, 10, 0, 1, 0, 1, 0, 0));
      await(() -> orderEventsCount.get() == 2);

      long amendCorr = api.amend(602, 501, 26_000_000_000L, 15, -2, true, 0, 0);
      await(() -> sideA.outboundCount() == 4);
      sideA.enqueue(amendOrderResponseV24(6, 4, 14_000, 602, amendCorr, 9_602, 501, 15, 7, 1, 0, 8_604, 4));
      await(() -> fillEventsCount.get() == 4);
      assertEquals(1, api.correlationState(amendCorr));
      assertEquals(2, orderEventsCount.get());

      sideA.enqueue(orderFillsContinued(7, 4, 14_000, 602, amendCorr, 9_602, 501, 1, 8_605, 3));
      await(() -> orderEventsCount.get() == 3 && fillEventsCount.get() == 5);
      assertEquals(2, api.correlationState(amendCorr));
      assertEquals(LocalOrderStateStore.STATE_PARTIALLY_FILLED, api.orderStateByOrderId(9_602));
      assertEquals(8L, api.remainingQuantity(9_602));

      // 3. 2-part speed-bumped OrderPlaced (v24, queued qty 12, fills 5 + 4 and remainder canceled IOC).
      long queuedCorr = api.newLimit(603, 501, 26_000_000_000L, 12, -2, true, 0, 0, -1, 0, 0, 0);
      await(() -> sideA.outboundCount() == 5);
      sideA.enqueue(newOrderResponseV24(8, 5, 15_000, 603, queuedCorr, 9_603, 501, 12, 0, 4, 0, 1, 0, 0));
      await(() -> api.orderStateByOrderId(9_603) == LocalOrderStateStore.STATE_QUEUED);

      sideA.enqueue(orderPlacedV24(9, 5, 17_000, 603, queuedCorr, 9_603, 501, 12, 9, 3, 0, 8_606, 5));
      await(() -> fillEventsCount.get() == 6);
      assertEquals(4, orderEventsCount.get()); // OrderPlaced event not published until final continuation

      sideA.enqueue(orderFillsContinued(10, 5, 17_000, 603, queuedCorr, 9_603, 501, 1, 8_607, 4));
      await(() -> orderEventsCount.get() == 5 && fillEventsCount.get() == 7);
      assertEquals(LocalOrderStateStore.STATE_CANCELED, api.orderStateByOrderId(9_603));
      assertEquals(3L, api.remainingQuantity(9_603));
      assertEquals(603L, lastOrderEvent[0]);
      assertEquals(9_603L, lastOrderEvent[1]);
      assertEquals(17_000L, lastOrderEvent[2]);
      assertTrue(api.isReady(GatewaySide.A));
    }
  }

  public void testCorruptOrphanMismatchedInterleavedAndUnderfilledContinuationsFailClosed()
      throws Exception {
    // 1. Orphan OrderFillsContinued without a preceding response.
    MutableClock clock1 = new MutableClock();
    ScriptedTransport sideA1 = new ScriptedTransport();
    ScriptedTransport sideB1 = new ScriptedTransport();
    OpenOrderRecoveryCache recovery1 =
        new OpenOrderRecoveryCache(clock1, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    try (StarbaseCredentials credA = credentials('a');
        StarbaseCredentials credB = credentials('b');
        StarbaseOrderEntryApi api = pairedApi(clock1, credA, credB, recovery1, sideA1, sideB1)) {
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA1.outboundCount() == 1 && sideB1.outboundCount() == 1);
      sideA1.enqueue(logonConfirmation(1, 1));
      sideB1.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));
      sideA1.enqueue(orderFillsContinued(2, 1, 12_345, 701, 1, 9_701, 501, 1, 8_701, 2));
      await(() -> !api.isReady());
    }

    // 2. Mismatched orderId on OrderFillsContinued.
    assertContinuationFailsClosed(
        (sideA, corr) -> {
          sideA.enqueue(
              newOrderResponseV24(
                  2, 2, 12_345, 702, corr, 9_702, 501, 10, 6, 1, NewOrderRequestEncoder.MARKET_LIMIT, 0, 8_702, 3));
          sideA.enqueue(orderFillsContinued(3, 2, 12_345, 702, corr, 9_999, 501, 1, 8_703, 3));
        });

    // 3. Interleaved application message before OrderFillsContinued arrives.
    assertContinuationFailsClosed(
        (sideA, corr) -> {
          sideA.enqueue(
              newOrderResponseV24(
                  2, 2, 12_345, 702, corr, 9_702, 501, 10, 6, 1, NewOrderRequestEncoder.MARKET_LIMIT, 0, 8_702, 3));
          sideA.enqueue(ordersCanceled(3, 2, 702, 9_702, 501, 3));
        });

    // 4. Final OrderFillsContinued sum < totalFilled.
    assertContinuationFailsClosed(
        (sideA, corr) -> {
          sideA.enqueue(
              newOrderResponseV24(
                  2, 2, 12_345, 702, corr, 9_702, 501, 10, 6, 1, NewOrderRequestEncoder.MARKET_LIMIT, 0, 8_702, 3));
          sideA.enqueue(orderFillsContinued(3, 2, 12_345, 702, corr, 9_702, 501, 1, 8_703, 2));
        });
  }

  public void testVersionTwentyFiveCrossSessionOrdersCanceledAppliesExactCancelWithCancelSource()
      throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB)) {
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));

      long corr = api.newLimit(750, 501, 25_000_000_000L, 10, -2, true, 0, 0, 1, 0, 0, 0);
      await(() -> sideA.outboundCount() == 2);
      sideA.enqueue(newOrderResponseV24(2, 2, 12_000, 750, corr, 9_750, 501, 10, 0, 1, 0, 1, 0, 0));
      await(() -> api.orderStateByOrderId(9_750) == LocalOrderStateStore.STATE_OPEN);

      sideA.enqueue(ordersCanceledV25(3, 2, 750, 9_750, 501, 0, 55_001L, 42));
      await(() -> api.orderStateByOrderId(9_750) == LocalOrderStateStore.STATE_CANCELED);
      assertTrue(api.isReady(GatewaySide.A));
    }
  }

  public void testUnexpectedLiquidationFillFailsClosedWhenNotOptedIn() throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB)) {
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));

      ByteBuffer liquidation = orderFilled(2, 1, 777, 888, 501, 9_999, 5, 5);
      liquidation.putShort(TcpHeaderCodec.VERSION_OFFSET, (short) 22);
      liquidation.put(TcpHeaderCodec.ENCODED_LENGTH + 20 + 59, (byte) 4);
      sideA.enqueue(liquidation);
      await(() -> !api.isReady());
    }
  }

  public void testMismatchedLiquidationNotificationsPairRejectedAtConstruction() {
    MutableClock clock = new MutableClock();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b')) {
      assertThrows(
          IllegalArgumentException.class,
          () ->
              new StarbaseOrderEntryApi(
                  context(clock, GatewaySide.A, true),
                  credentialsA,
                  context(clock, GatewaySide.B, false),
                  credentialsB,
                  recovery,
                  ctx -> new ScriptedTransport()));
    }
  }

  public void testUnexpectedPositionMovedFailsClosedWhenNotOptedIn() throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    AtomicInteger moveCount = new AtomicInteger();
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB)) {
      api.getPositionMovesChannel()
          .addListener((ts, exec, inst, match, px, qty, exp, side, role, reason) -> moveCount.incrementAndGet());
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));

      sideA.enqueue(
          positionMoved(
              2, 1, 21_000L, 7_900L, 501L, 88_001L, 41_000_000_000L, 5L, -2, -1, 1, 1));
      await(() -> !api.isReady());
      assertEquals(0, moveCount.get());
    }
  }

  public void testOptedInLiquidationNotificationsDeduplicateAcrossABAndHandleMixedOrderFilled()
      throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    AtomicInteger moveCount = new AtomicInteger();
    long[] moveLongs = new long[6];
    int[] moveInts = new int[4];
    AtomicInteger liqFillCount = new AtomicInteger();
    long[] liqFillLongs = new long[9];
    int[] liqFillInts = new int[4];
    AtomicInteger clientFillCount = new AtomicInteger();
    long[] lastClientFill = new long[2];
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB, true)) {
      assertTrue(api.getPositionMovesChannel() == api.getPositionMovesChannel());
      assertTrue(api.getLiquidationFillsChannel() == api.getLiquidationFillsChannel());
      api.getPositionMovesChannel()
          .addListener(
              (ts, exec, inst, match, px, qty, exp, side, role, reason) -> {
                moveLongs[0] = ts;
                moveLongs[1] = exec;
                moveLongs[2] = inst;
                moveLongs[3] = match;
                moveLongs[4] = px;
                moveLongs[5] = qty;
                moveInts[0] = exp;
                moveInts[1] = side;
                moveInts[2] = role;
                moveInts[3] = reason;
                moveCount.incrementAndGet();
              });
      api.getLiquidationFillsChannel()
          .addListener(
              (ts, exec, clOrd, ord, inst, match, px, fillQty, fillExp, totQty, totExp, side, flags) -> {
                liqFillLongs[0] = ts;
                liqFillLongs[1] = exec;
                liqFillLongs[2] = clOrd;
                liqFillLongs[3] = ord;
                liqFillLongs[4] = inst;
                liqFillLongs[5] = match;
                liqFillLongs[6] = px;
                liqFillLongs[7] = fillQty;
                liqFillLongs[8] = totQty;
                liqFillInts[0] = fillExp;
                liqFillInts[1] = totExp;
                liqFillInts[2] = side;
                liqFillInts[3] = flags;
                liqFillCount.incrementAndGet();
              });
      api.getFillsChannel()
          .addListener(
              (orderId, matchId, timestamp) -> {
                lastClientFill[0] = orderId;
                lastClientFill[1] = matchId;
                clientFillCount.incrementAndGet();
              });
      api.setReferenceDataReady(true);
      api.start();

      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      assertOptedInLogon(sideA.outboundFrame(0));
      assertOptedInLogon(sideB.outboundFrame(0));
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));

      sideA.enqueue(
          positionMoved(
              2,
              1,
              21_000L,
              7_900L,
              501L,
              88_001L,
              41_000_000_000L,
              5L,
              -2,
              PositionMovedDecoder.SIDE_SELL,
              PositionMovedDecoder.ROLE_TAKER,
              PositionMovedDecoder.REASON_ADL));
      await(() -> moveCount.get() == 1);
      assertEquals(21_000L, moveLongs[0]);
      assertEquals(7_900L, moveLongs[1]);
      assertEquals(501L, moveLongs[2]);
      assertEquals(88_001L, moveLongs[3]);
      assertEquals(41_000_000_000L, moveLongs[4]);
      assertEquals(5L, moveLongs[5]);
      assertEquals(-2, moveInts[0]);
      assertEquals(PositionMovedDecoder.SIDE_SELL, moveInts[1]);
      assertEquals(PositionMovedDecoder.ROLE_TAKER, moveInts[2]);
      assertEquals(PositionMovedDecoder.REASON_ADL, moveInts[3]);

      // Identical A/B duplicate on side B is deduplicated without publishing or closing readiness.
      sideB.enqueue(
          positionMoved(
              2,
              1,
              21_000L,
              7_900L,
              501L,
              88_001L,
              41_000_000_000L,
              5L,
              -2,
              PositionMovedDecoder.SIDE_SELL,
              PositionMovedDecoder.ROLE_TAKER,
              PositionMovedDecoder.REASON_ADL));
      sideB.enqueue(heartbeat(3, 1, false));
      await(() -> sideB.readInvocationCount() >= 4);
      assertEquals(1, moveCount.get());
      assertTrue(api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));

      // Place one client order on side A, then deliver a mixed OrderFilled carrying both the
      // client fill and an exchange-initiated liquidation fill, plus the B-side duplicate of the
      // liquidation fill.
      long correlation =
          api.newLimit(101, 501, 25_000_000_000L, 10, -2, true, 0, 0, 1, 0, 0, 0);
      await(() -> sideA.outboundCount() == 2);
      sideA.enqueue(newOrderResponse(3, 2, 101, correlation, 9_001, 501, 10, 0));
      await(() -> api.orderStateByOrderId(9_001) == LocalOrderStateStore.STATE_OPEN);

      sideA.enqueue(
          mixedOrderFilled(
              4,
              2,
              22_000L,
              7_950L,
              101L,
              9_001L,
              501L,
              8_001L,
              3L,
              3L,
              0L,
              99_001L,
              501L,
              89_001L,
              25_000_000_000L,
              4L,
              4L,
              -1,
              OrderFilledDecoder.FLAG_IS_LIQUIDATION | OrderFilledDecoder.FLAG_IS_FULLY_FILLED));
      await(() -> clientFillCount.get() == 1 && liqFillCount.get() == 1);
      assertEquals(7L, api.remainingQuantity(9_001));
      assertEquals(LocalOrderStateStore.STATE_PARTIALLY_FILLED, api.orderStateByOrderId(9_001));
      assertEquals(LocalOrderStateStore.STATE_EMPTY, api.orderStateByOrderId(99_001));
      assertEquals(9_001L, lastClientFill[0]);
      assertEquals(8_001L, lastClientFill[1]);
      assertEquals(22_000L, liqFillLongs[0]);
      assertEquals(7_950L, liqFillLongs[1]);
      assertEquals(0L, liqFillLongs[2]);
      assertEquals(99_001L, liqFillLongs[3]);
      assertEquals(501L, liqFillLongs[4]);
      assertEquals(89_001L, liqFillLongs[5]);
      assertEquals(25_000_000_000L, liqFillLongs[6]);
      assertEquals(4L, liqFillLongs[7]);
      assertEquals(4L, liqFillLongs[8]);
      assertEquals(-2, liqFillInts[0]);
      assertEquals(-2, liqFillInts[1]);
      assertEquals(-1, liqFillInts[2]);
      assertEquals(6, liqFillInts[3]);

      ByteBuffer sideBLiqCopy =
          liquidationOrderFilled(
              4,
              1,
              22_000L,
              7_950L,
              0L,
              99_001L,
              501L,
              89_001L,
              25_000_000_000L,
              4L,
              4L,
              -1,
              OrderFilledDecoder.FLAG_IS_LIQUIDATION | OrderFilledDecoder.FLAG_IS_FULLY_FILLED);
      sideB.enqueue(sideBLiqCopy);
      sideB.enqueue(heartbeat(5, 1, false));
      await(() -> sideB.readInvocationCount() >= 6);
      assertEquals(1, liqFillCount.get());
      assertEquals(1, clientFillCount.get());
      assertTrue(api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));
    }
  }

  public void testContradictoryDuplicatePositionMovedAndLiquidationFillCollisionFailClosed()
      throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    AtomicInteger moveCount = new AtomicInteger();
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB, true)) {
      api.getPositionMovesChannel()
          .addListener((ts, exec, inst, match, px, qty, exp, side, role, reason) -> moveCount.incrementAndGet());
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));

      sideA.enqueue(
          positionMoved(2, 1, 21_000L, 7_900L, 501L, 88_001L, 41_000_000_000L, 5L, -2, -1, 1, 1));
      await(() -> moveCount.get() == 1);
      // Same matchId on side B with different quantity -> fail closed without publishing.
      sideB.enqueue(
          positionMoved(2, 1, 21_000L, 7_900L, 501L, 88_001L, 41_000_000_000L, 6L, -2, -1, 1, 1));
      await(() -> !api.isReady());
      assertEquals(1, moveCount.get());
    }

    // Liquidation fill colliding with a client-submitted orderId in LocalOrderStateStore fails closed.
    MutableClock clock2 = new MutableClock();
    ScriptedTransport sideA2 = new ScriptedTransport();
    ScriptedTransport sideB2 = new ScriptedTransport();
    OpenOrderRecoveryCache recovery2 =
        new OpenOrderRecoveryCache(
            clock2, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    AtomicInteger liqCount2 = new AtomicInteger();
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock2, credentialsA, credentialsB, recovery2, sideA2, sideB2, true)) {
      api.getLiquidationFillsChannel()
          .addListener(
              (ts, exec, clOrd, ord, inst, match, px, fq, fe, tq, te, side, flags) ->
                  liqCount2.incrementAndGet());
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA2.outboundCount() == 1 && sideB2.outboundCount() == 1);
      sideA2.enqueue(logonConfirmation(1, 1));
      sideB2.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));

      long correlation =
          api.newLimit(101, 501, 25_000_000_000L, 10, -2, true, 0, 0, 1, 0, 0, 0);
      await(() -> sideA2.outboundCount() == 2);
      sideA2.enqueue(newOrderResponse(2, 2, 101, correlation, 9_001, 501, 10, 0));
      await(() -> api.orderStateByOrderId(9_001) == LocalOrderStateStore.STATE_OPEN);

      sideA2.enqueue(
          liquidationOrderFilled(
              3,
              2,
              22_000L,
              7_950L,
              101L,
              9_001L,
              501L,
              89_002L,
              25_000_000_000L,
              2L,
              2L,
              1,
              OrderFilledDecoder.FLAG_IS_LIQUIDATION));
      await(() -> !api.isReady());
      assertEquals(0, liqCount2.get());
      assertEquals(10L, api.remainingQuantity(9_001));
    }

    // Contradictory duplicate liquidation fill across A/B fails closed without publishing twice.
    MutableClock clock3 = new MutableClock();
    ScriptedTransport sideA3 = new ScriptedTransport();
    ScriptedTransport sideB3 = new ScriptedTransport();
    OpenOrderRecoveryCache recovery3 =
        new OpenOrderRecoveryCache(
            clock3, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    AtomicInteger liqCount3 = new AtomicInteger();
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock3, credentialsA, credentialsB, recovery3, sideA3, sideB3, true)) {
      api.getLiquidationFillsChannel()
          .addListener(
              (ts, exec, clOrd, ord, inst, match, px, fq, fe, tq, te, side, flags) ->
                  liqCount3.incrementAndGet());
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA3.outboundCount() == 1 && sideB3.outboundCount() == 1);
      sideA3.enqueue(logonConfirmation(1, 1));
      sideB3.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));

      sideA3.enqueue(
          liquidationOrderFilled(
              2, 1, 22_000L, 7_950L, 0L, 99_001L, 501L, 89_005L, 25_000_000_000L, 4L, 4L, -1, 6));
      await(() -> liqCount3.get() == 1);
      sideB3.enqueue(
          liquidationOrderFilled(
              2, 1, 22_000L, 7_950L, 0L, 99_001L, 501L, 89_005L, 25_000_000_000L, 5L, 5L, -1, 6));
      await(() -> !api.isReady());
      assertEquals(1, liqCount3.get());
    }
  }

  public void testWarmedLiquidationChannelsAllocateNothingAfterWarmup() {
    ThreadMXBean bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    if (!bean.isThreadAllocatedMemorySupported()) {
      return;
    }
    bean.setThreadAllocatedMemoryEnabled(true);
    StarbasePositionMoveChannel moves = new StarbasePositionMoveChannel();
    StarbaseLiquidationFillChannel liqFills = new StarbaseLiquidationFillChannel();
    assertThrows(NullPointerException.class, () -> moves.addListener(null));
    assertThrows(NullPointerException.class, () -> liqFills.addListener(null));
    long[] sink = new long[1];
    var moveSub =
        moves.addListener(
            (ts, exec, inst, match, px, qty, exp, side, role, reason) -> sink[0] += match);
    var fillSub =
        liqFills.addListener(
            (ts, exec, clOrd, ord, inst, match, px, fq, fe, tq, te, side, flags) ->
                sink[0] += match);
    assertEquals(1, moves.listenerCount());
    assertEquals(1, liqFills.listenerCount());
    for (int iteration = 0; iteration < 500_000; iteration++) {
      moves.publish(1L, 2L, 501L, iteration, 40_000_000_000L, 5L, -2, -1, 1, 1);
      liqFills.publish(1L, 2L, 0L, 99L, 501L, iteration, 25_000_000_000L, 4L, -2, 4L, -2, -1, 6);
    }
    long threadId = Thread.currentThread().threadId();
    long before = bean.getThreadAllocatedBytes(threadId);
    for (int iteration = 0; iteration < 100_000; iteration++) {
      moves.publish(1L, 2L, 501L, iteration, 40_000_000_000L, 5L, -2, -1, 1, 1);
      liqFills.publish(1L, 2L, 0L, 99L, 501L, iteration, 25_000_000_000L, 4L, -2, 4L, -2, -1, 6);
    }
    assertEquals(
        0L,
        bean.getThreadAllocatedBytes(threadId) - before,
        "liquidation channels allocated bytes");
    assertTrue(sink[0] != 0L);
    moveSub.close();
    fillSub.close();
    assertEquals(0, moves.listenerCount());
    assertEquals(0, liqFills.listenerCount());
  }

  public void testVersionSeventeenCrossSessionCancellationUsesUnsolicitedOriginEvent()
      throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    AtomicInteger orderEventCount = new AtomicInteger();
    AtomicInteger fillEventCount = new AtomicInteger();
    long[] lastOrderEvent = new long[3];
    long clientOrderId = Long.MIN_VALUE + 11;
    long orderId = Long.MIN_VALUE + 7;
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB)) {
      api.getOrderEventsChannel().addListener((key, value, timestamp) -> {
        lastOrderEvent[0] = key;
        lastOrderEvent[1] = value;
        lastOrderEvent[2] = timestamp;
        orderEventCount.incrementAndGet();
      });
      api.getFillsChannel().addListener((key, value, timestamp) -> fillEventCount.incrementAndGet());
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      assertLogon(sideA.outboundFrame(0));
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));

      long correlation =
          api.newLimit(clientOrderId, 501, 25_000_000_000L, 10, -2, true, 0, 0, 1, 0, 0, 0);
      await(() -> sideA.outboundCount() == 2);
      sideA.enqueue(newOrderResponse(2, 2, clientOrderId, correlation, orderId, 501, 10, 0));
      await(() -> orderEventCount.get() == 1);
      sideA.enqueue(orderFilled(3, 2, clientOrderId, orderId, 501, 8_001, 3, 3));
      await(() -> fillEventCount.get() == 1 && api.remainingQuantity(orderId) == 7);

      ByteBuffer cancellation = ordersCanceled(4, 2, clientOrderId, orderId, 501, 3);
      cancellation.put(32 + 21 + 33, (byte) 12);
      sideA.enqueue(cancellation);
      await(() -> orderEventCount.get() == 2);
      assertEquals(LocalOrderStateStore.STATE_CANCELED, api.orderStateByOrderId(orderId));
      assertEquals(7L, api.remainingQuantity(orderId));
      assertEquals(clientOrderId, lastOrderEvent[0]);
      assertEquals(orderId, lastOrderEvent[1]);
      assertEquals(18_000L, lastOrderEvent[2]);
      assertEquals(1, fillEventCount.get());
      assertEquals(2, sideA.outboundCount());
      assertEquals(1, sideB.outboundCount());
      assertTrue(api.isReady());
    }
  }

  public void testCrossSessionCancellationCorruptIdentityAndFillTotalsCloseReadiness()
      throws Exception {
    assertUnsolicitedCancellationFailsClosed(502, 0, false);
    assertUnsolicitedCancellationFailsClosed(501, 1, false);
    assertUnsolicitedCancellationFailsClosed(501, 0, true);
  }

  private static void assertUnsolicitedCancellationFailsClosed(
      long instrumentId, long totalFilled, boolean nullFilled) throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    AtomicInteger events = new AtomicInteger();
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB)) {
      api.getOrderEventsChannel().addListener((key, value, timestamp) -> events.incrementAndGet());
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));
      long correlation =
          api.newLimit(101, 501, 25_000_000_000L, 10, -2, true, 0, 0, 1, 0, 0, 0);
      await(() -> sideA.outboundCount() == 2);
      sideA.enqueue(newOrderResponse(2, 2, 101, correlation, 9_001, 501, 10, 0));
      await(() -> events.get() == 1);
      ByteBuffer cancellation = ordersCanceled(3, 2, 101, 9_001, instrumentId, totalFilled);
      if (nullFilled) {
        Decimal72Codec.putNull(cancellation, 32 + 21 + 24);
      }
      sideA.enqueue(cancellation);
      await(() -> !api.isReady());
      assertEquals(1, events.get());
      assertThrows(IllegalStateException.class, () -> api.cancel(101, 501));
    }
  }

  public void testCommandRejectsCompleteCorrelationsWithoutInventingStateChanges()
      throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB)) {
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));
      long newCorrelation =
          api.newLimit(301, 501, 25_000_000_000L, 10, -2, true, 0, 0, 1, 0, 0, 0);
      await(() -> sideA.outboundCount() == 2);
      sideA.enqueue(newOrderResponse(2, 2, 301, newCorrelation, 9_201, 501, 10, 0));
      await(() -> api.orderStateByOrderId(9_201) == LocalOrderStateStore.STATE_OPEN);

      long amend = api.amend(301, 501, 26_000_000_000L, 10, -2, true, 0, 0);
      await(() -> sideA.outboundCount() == 3);
      sideA.enqueue(amendReject(3, 3, 301, amend, 9_201, 501, 30));
      await(() -> api.correlationState(amend) == 2);
      assertEquals(30, api.correlationResultCode(amend));
      assertEquals(LocalOrderStateStore.STATE_OPEN, api.orderStateByOrderId(9_201));

      long cancel = api.cancel(301, 501);
      await(() -> sideA.outboundCount() == 4);
      sideA.enqueue(cancelReject(4, 4, 301, cancel, 9_201, 501, 8));
      await(() -> api.correlationState(cancel) == 2);
      assertEquals(8, api.correlationResultCode(cancel));
      assertEquals(LocalOrderStateStore.STATE_OPEN, api.orderStateByOrderId(9_201));

      long mass = api.massCancel(Long.MIN_VALUE, 501, 0, 0);
      await(() -> sideA.outboundCount() == 5);
      sideA.enqueue(massCancelReject(5, 5, mass, 3));
      await(() -> api.correlationState(mass) == 2);
      assertEquals(3, api.correlationResultCode(mass));

      long rejectedNew =
          api.newMarket(302, 501, 5, -2, true, 0, 0, -1, 0, 0, 0);
      await(() -> sideA.outboundCount() == 6);
      sideA.enqueue(newOrderReject(6, 6, 302, rejectedNew, 9_202, 501, 29));
      await(
          () ->
              api.orderStateByClientOrderId(302) == LocalOrderStateStore.STATE_REJECTED
                  && api.correlationState(rejectedNew) == 2);
      assertEquals(29, api.correlationResultCode(rejectedNew));
      assertTrue(api.isReady(GatewaySide.A));
    }
  }

  public void testResponseQuantityExponentMismatchFailsClosed() throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB)) {
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));
      long correlation =
          api.newLimit(401, 501, 25_000_000_000L, 10, -2, true, 0, 0, 1, 0, 0, 0);
      await(() -> sideA.outboundCount() == 2);
      ByteBuffer mismatched =
          newOrderResponse(2, 2, 401, correlation, 9_301, 501, 10, 0);
      int body = TcpHeaderCodec.ENCODED_LENGTH;
      Decimal72Codec.put(mismatched, body + 56, 10, -3);
      Decimal72Codec.put(mismatched, body + 65, 0, -3);
      Decimal72Codec.put(mismatched, body + 74, 10, -3);
      sideA.enqueue(mismatched);
      await(() -> !api.isReady());
      assertEquals(LocalOrderStateStore.STATE_PENDING, api.orderStateByClientOrderId(401));
    }
  }

  public void testVersionNineteenNewOrderResponsesRequireTheExactSubmittedWireFlags()
      throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB)) {
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));

      long limitCorrelation =
          api.newLimit(501, 501, 25_000_000_000L, 10, -2, true, 0, 0, 1, 0, 0x13, 0);
      await(() -> sideA.outboundCount() == 2);
      assertEquals(0x13, NewOrderRequestDecoder.flags(sideA.outboundFrame(1), 0));
      sideA.enqueue(
          echoedFlags(newOrderResponse(2, 2, 501, limitCorrelation, 9_501, 501, 10, 0), 0x13));
      await(() -> api.orderStateByOrderId(9_501) == LocalOrderStateStore.STATE_OPEN);

      long marketCorrelation = api.newMarket(502, 501, 10, -2, true, 0, 0, 1, 0, 0x01, 0);
      await(() -> sideA.outboundCount() == 3);
      int marketWireFlags = 0x01 | NewOrderRequestEncoder.MARKET_LIMIT;
      assertEquals(marketWireFlags, NewOrderRequestDecoder.flags(sideA.outboundFrame(2), 0));
      sideA.enqueue(
          echoedFlags(
              newOrderResponseOutcome(
                  3, 3, 502, marketCorrelation, 9_502, 501, 10, 2, 8_502, 10),
              marketWireFlags));
      await(() -> api.orderStateByOrderId(9_502) == LocalOrderStateStore.STATE_FILLED);

      long legacyCorrelation =
          api.newLimit(503, 501, 25_000_000_000L, 10, -2, true, 0, 0, 1, 0, 0x02, 0);
      await(() -> sideA.outboundCount() == 4);
      sideA.enqueue(newOrderResponse(4, 4, 503, legacyCorrelation, 9_503, 501, 10, 0));
      await(() -> api.orderStateByOrderId(9_503) == LocalOrderStateStore.STATE_OPEN);
      assertTrue(api.isReady(GatewaySide.A));
    }
  }

  public void testVersionNineteenEchoedFlagMismatchFailsClosedBeforePlacement()
      throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB)) {
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));

      long correlation =
          api.newLimit(504, 501, 25_000_000_000L, 10, -2, true, 0, 0, 1, 0, 0x02, 0);
      await(() -> sideA.outboundCount() == 2);
      sideA.enqueue(
          echoedFlags(newOrderResponse(2, 2, 504, correlation, 9_504, 501, 10, 0), 0x00));
      await(() -> !api.isReady());
      assertEquals(LocalOrderStateStore.STATE_PENDING, api.orderStateByClientOrderId(504));
      assertEquals(LocalOrderStateStore.STATE_EMPTY, api.orderStateByOrderId(9_504));
    }
  }

  public void testCancelResponseQuantityMismatchFailsClosed() throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB)) {
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));
      long newCorrelation =
          api.newLimit(402, 501, 25_000_000_000L, 10, -2, true, 0, 0, 1, 0, 0, 0);
      await(() -> sideA.outboundCount() == 2);
      sideA.enqueue(newOrderResponse(2, 2, 402, newCorrelation, 9_302, 501, 10, 0));
      await(() -> api.orderStateByOrderId(9_302) == LocalOrderStateStore.STATE_OPEN);
      long cancelCorrelation = api.cancel(402, 501);
      await(() -> sideA.outboundCount() == 3);

      sideA.enqueue(cancelOrderResponse(3, 3, 402, cancelCorrelation, 9_302, 501, 10, 1));
      await(() -> !api.isReady(GatewaySide.A));
      assertEquals(LocalOrderStateStore.STATE_OPEN, api.orderStateByOrderId(9_302));
    }
  }

  public void testIdleOrderFlowStaysOpenWithHeartbeatsUntilExactPeerInactivityBoundary()
      throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB)) {
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));

      clock.now = Duration.ofSeconds(1).toNanos();
      await(
          () ->
              sideA.outboundTemplateCount(HeartbeatCodec.TEMPLATE_ID) == 1
                  && sideB.outboundTemplateCount(HeartbeatCodec.TEMPLATE_ID) == 1);
      sideA.enqueue(heartbeat(2, 2, false));
      sideB.enqueue(heartbeat(2, 2, false));
      sideA.enqueue(testRequest(3, 2, 71));
      sideB.enqueue(testRequest(3, 2, 72));
      await(
          () ->
              sideA.outboundTemplateCount(HeartbeatCodec.TEMPLATE_ID) == 2
                  && sideB.outboundTemplateCount(HeartbeatCodec.TEMPLATE_ID) == 2);
      await(() -> sideA.readInvocationCount() >= 4 && sideB.readInvocationCount() >= 4);
      assertEquals(
          71L,
          HeartbeatCodec.correlationId(sideA.outboundFrame(sideA.outboundCount() - 1), 0));
      assertEquals(
          72L,
          HeartbeatCodec.correlationId(sideB.outboundFrame(sideB.outboundCount() - 1), 0));
      assertTrue(api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));

      clock.now = Duration.ofSeconds(119).toNanos();
      await(
          () ->
              sideA.outboundTemplateCount(HeartbeatCodec.TEMPLATE_ID) >= 3
                  && sideB.outboundTemplateCount(HeartbeatCodec.TEMPLATE_ID) >= 3);
      assertTrue(api.isReady(), "no order listeners or commands must not close an idle session");
      clock.now = Duration.ofSeconds(121).toNanos();
      await(() -> !api.isReady());
    }
  }

  public void testAmbiguousOriginWriteNeverRetriesThePeerAndLeavesRecoveryClosed()
      throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB)) {
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));
      sideA.failNextWrite();

      assertThrows(
          IllegalStateException.class,
          () ->
              api.newMarket(501, 501, 5, -2, true, 0, 0, 1, 0, 0, 0));
      assertEquals(1, sideB.outboundCount());
      assertEquals(LocalOrderStateStore.STATE_PENDING, api.orderStateByClientOrderId(501));
      await(() -> !api.isReady());
      assertEquals(1, sideB.outboundCount());
    }
  }

  public void testWarmedPublicNewOrderRoutingAllocatesNothingOnTheCallerHotPath()
      throws Exception {
    ThreadMXBean bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    if (!bean.isThreadAllocatedMemorySupported()) {
      return;
    }
    bean.setThreadAllocatedMemoryEnabled(true);
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB)) {
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));
      sideA.discardWrites();
      for (int pass = 0; pass < 3; pass++) {
        submitMarkets(api, 10_000L + pass * 1_000, 1_000);
      }
      long threadId = Thread.currentThread().threadId();
      long before = bean.getThreadAllocatedBytes(threadId);
      submitMarkets(api, 20_000L, 1_000);
      assertEquals(
          0L,
          bean.getThreadAllocatedBytes(threadId) - before,
          "public new-order routing hot path allocated bytes");
    }
  }

  private static void submitMarkets(StarbaseOrderEntryApi api, long firstClientOrderId, int count) {
    for (int iteration = 0; iteration < count; iteration++) {
      api.newMarket(firstClientOrderId + iteration, 501, 5, -2, true, 0, 0, 1, 0, 0, 0);
    }
  }

  private static void assertSnapshotNeverReady(
      io.contek.invoker.deribit.starbase.rest.OpenOrderSnapshotLoader loader)
      throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, loader);
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB)) {
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(
          () ->
              api.isAuthenticated(GatewaySide.A)
                  && api.isAuthenticated(GatewaySide.B));
      assertFalse(api.isReady());
    }
  }

  private static StarbaseOrderEntryApi pairedApi(
      MutableClock clock,
      StarbaseCredentials credentialsA,
      StarbaseCredentials credentialsB,
      OpenOrderRecoveryCache recovery,
      ScriptedTransport sideA,
      ScriptedTransport sideB) {
    return pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB, false);
  }

  private static StarbaseOrderEntryApi pairedApi(
      MutableClock clock,
      StarbaseCredentials credentialsA,
      StarbaseCredentials credentialsB,
      OpenOrderRecoveryCache recovery,
      ScriptedTransport sideA,
      ScriptedTransport sideB,
      boolean liquidationNotifications) {
    Function<StarbaseOrderEntryContext, OrderEntryDuplexTransport> transports =
        context -> context.gatewaySide() == GatewaySide.A ? sideA : sideB;
    return new StarbaseOrderEntryApi(
        context(clock, GatewaySide.A, liquidationNotifications),
        credentialsA,
        context(clock, GatewaySide.B, liquidationNotifications),
        credentialsB,
        recovery,
        transports);
  }

  private static StarbaseOrderEntryContext context(MutableClock clock, GatewaySide side) {
    return context(clock, side, false);
  }

  private static StarbaseOrderEntryContext context(
      MutableClock clock, GatewaySide side, boolean liquidationNotifications) {
    return new StarbaseOrderEntryContext(
        new InetSocketAddress("127.0.0.1", side == GatewaySide.A ? 4210 : 4211),
        ProductGroup.BTC,
        side,
        Duration.ofSeconds(1),
        Duration.ofMinutes(2),
        4096,
        4096,
        IoPolicy.BLOCKING,
        clock,
        liquidationNotifications);
  }

  private static StarbaseCredentials credentials(char suffix) {
    return new StarbaseCredentials(new char[] {'c', suffix}, new char[] {'s', suffix});
  }

  private static void assertLogon(ByteBuffer frame) {
    LogonDecoder.validate(frame, 0);
    assertEquals(25, LogonDecoder.schemaVersion(frame, 0));
    assertEquals(1, LogonDecoder.resetSequenceNumber(frame, 0));
    assertEquals(0, LogonDecoder.liquidationNotifications(frame, 0));
  }

  private static void assertOptedInLogon(ByteBuffer frame) {
    LogonDecoder.validate(frame, 0);
    assertEquals(25, LogonDecoder.schemaVersion(frame, 0));
    assertEquals(1, LogonDecoder.resetSequenceNumber(frame, 0));
    assertEquals(1, LogonDecoder.liquidationNotifications(frame, 0));
  }

  private static ByteBuffer logonConfirmation(long sequence, long acknowledgment) {
    ByteBuffer frame = frame(40);
    LogonConfirmationCodec.encode(frame, 0, 1, 25, sequence, acknowledgment, 1);
    frame.putShort(TcpHeaderCodec.VERSION_OFFSET, (short) 12);
    return frame;
  }

  private static ByteBuffer heartbeat(long sequence, long acknowledgment, boolean resend) {
    ByteBuffer frame = frame(40);
    HeartbeatCodec.encode(frame, 0, 0, sequence, acknowledgment, 1);
    frame.putShort(TcpHeaderCodec.VERSION_OFFSET, (short) 0);
    if (resend) {
      frame.put(TcpHeaderCodec.FLAGS_OFFSET, (byte) TcpHeaderCodec.FLAG_RESEND);
    }
    return frame;
  }

  private static ByteBuffer testRequest(
      long sequence, long acknowledgment, long correlationId) {
    ByteBuffer frame = frame(40);
    TestRequestCodec.encode(frame, 0, correlationId, sequence, acknowledgment, 1);
    frame.putShort(TcpHeaderCodec.VERSION_OFFSET, (short) 0);
    return frame;
  }

  private static ByteBuffer loggedOut(long sequence, long acknowledgment, String reason) {
    ByteBuffer frame = frame(128);
    LoggedOutCodec.encode(frame, 0, reason.toCharArray(), sequence, acknowledgment, 1);
    frame.putShort(TcpHeaderCodec.VERSION_OFFSET, (short) 0);
    return frame;
  }

  private static ByteBuffer newOrderResponse(
      long sequence,
      long acknowledgment,
      long clientOrderId,
      long correlationId,
      long orderId,
      long instrumentId,
      long quantity,
      long totalFilled) {
    return newOrderResponseOutcome(
        sequence,
        acknowledgment,
        clientOrderId,
        correlationId,
        orderId,
        instrumentId,
        quantity,
        1,
        0,
        totalFilled);
  }

  private static ByteBuffer newOrderResponseOutcome(
      long sequence,
      long acknowledgment,
      long clientOrderId,
      long correlationId,
      long orderId,
      long instrumentId,
      long quantity,
      int status,
      long matchId,
      long fillQuantity) {
    int fillCount = fillQuantity == 0 ? 0 : 1;
    int messageLength = 134 + fillCount * 25;
    ByteBuffer frame = frame((messageLength + 7) & ~7);
    TcpHeaderCodec.encode(
        frame, 0, 0, messageLength, 200, 5, sequence, acknowledgment, 12_345);
    int body = TcpHeaderCodec.ENCODED_LENGTH;
    frame.putLong(body, 12_345);
    frame.putLong(body + 8, 7_001);
    frame.putLong(body + 16, clientOrderId);
    frame.putLong(body + 24, correlationId);
    frame.putLong(body + 32, orderId);
    frame.putLong(body + 40, instrumentId);
    frame.putLong(body + 48, 25_000_000_000L);
    Decimal72Codec.put(frame, body + 56, quantity, -2);
    Decimal72Codec.put(frame, body + 65, fillQuantity, -2);
    Decimal72Codec.put(frame, body + 74, quantity - fillQuantity, -2);
    frame.putLong(body + 83, 12_344);
    frame.put(body + 91, (byte) 1);
    frame.put(body + 92, (byte) status);
    frame.put(body + 93, (byte) 0);
    int fills = body + 94;
    frame.putShort(fills, (short) 25);
    frame.putShort(fills + 2, (short) fillCount);
    int legs = fills + 4;
    if (fillCount != 0) {
      frame.putLong(legs, matchId);
      frame.putLong(legs + 8, 25_000_000_000L);
      Decimal72Codec.put(frame, legs + 16, fillQuantity, -2);
      legs += 25;
    }
    frame.putShort(legs, (short) 34);
    frame.putShort(legs + 2, (short) 0);
    TcpHeaderCodec.zeroPadding(frame, 0, messageLength);
    return frame;
  }

  /** Re-stamps a legacy NewOrderResponse fixture at v19 with flags before its unchanged groups. */
  private static ByteBuffer echoedFlags(ByteBuffer legacy, int flags) {
    int legacyLength = TcpHeaderCodec.messageLength(legacy, 0);
    int messageLength = legacyLength + 2;
    int flagsOffset = TcpHeaderCodec.ENCODED_LENGTH + 94;
    ByteBuffer frame = frame((messageLength + 7) & ~7);
    for (int index = 0; index < flagsOffset; index++) {
      frame.put(index, legacy.get(index));
    }
    frame.putShort(flagsOffset, (short) flags);
    for (int index = flagsOffset; index < legacyLength; index++) {
      frame.put(index + 2, legacy.get(index));
    }
    frame.putShort(TcpHeaderCodec.MESSAGE_LENGTH_OFFSET, (short) messageLength);
    frame.putShort(TcpHeaderCodec.VERSION_OFFSET, (short) 19);
    TcpHeaderCodec.zeroPadding(frame, 0, messageLength);
    return frame;
  }

  private static ByteBuffer orderPlaced(
      long sequence,
      long acknowledgment,
      long clientOrderId,
      long correlationId,
      long orderId,
      long instrumentId,
      long quantity) {
    ByteBuffer frame = frame(128);
    TcpHeaderCodec.encode(frame, 0, 0, 128, 312, 8, sequence, acknowledgment, 17_000);
    int body = TcpHeaderCodec.ENCODED_LENGTH;
    frame.putLong(body, 17_000);
    frame.putLong(body + 8, 7_500);
    frame.putLong(body + 16, clientOrderId);
    frame.putLong(body + 24, orderId);
    frame.putLong(body + 32, instrumentId);
    frame.putLong(body + 40, 26_000_000_000L);
    Decimal72Codec.put(frame, body + 48, quantity, -2);
    Decimal72Codec.put(frame, body + 57, 0, -2);
    Decimal72Codec.put(frame, body + 66, quantity, -2);
    frame.put(body + 75, (byte) 1);
    frame.put(body + 76, (byte) 0);
    frame.put(body + 77, (byte) 0);
    frame.put(body + 78, (byte) 0);
    frame.put(body + 79, (byte) 0);
    frame.putLong(body + 80, correlationId);
    frame.putShort(body + 88, (short) 25);
    frame.putShort(body + 90, (short) 0);
    frame.putShort(body + 92, (short) 34);
    frame.putShort(body + 94, (short) 0);
    return frame;
  }

  private static ByteBuffer ordersCanceled(
      long sequence,
      long acknowledgment,
      long clientOrderId,
      long orderId,
      long instrumentId,
      long totalFilled) {
    ByteBuffer frame = frame(88);
    TcpHeaderCodec.encode(frame, 0, 0, 88, 310, 5, sequence, acknowledgment, 18_000);
    int body = TcpHeaderCodec.ENCODED_LENGTH;
    frame.putLong(body, 18_000);
    frame.putLong(body + 8, 7_600);
    frame.put(body + 16, (byte) 1);
    int dimensions = body + 17;
    frame.putShort(dimensions, (short) 35);
    frame.putShort(dimensions + 2, (short) 1);
    int order = dimensions + 4;
    frame.putLong(order, clientOrderId);
    frame.putLong(order + 8, orderId);
    frame.putLong(order + 16, instrumentId);
    Decimal72Codec.put(frame, order + 24, totalFilled, -2);
    frame.put(order + 33, (byte) 3);
    frame.put(order + 34, (byte) 0);
    return frame;
  }

  private static ByteBuffer orderFilled(
      long sequence,
      long acknowledgment,
      long clientOrderId,
      long orderId,
      long instrumentId,
      long matchId,
      long fillQuantity,
      long totalFilled) {
    ByteBuffer frame = frame(120);
    TcpHeaderCodec.encode(frame, 0, 0, 116, 300, 0, sequence, acknowledgment, 13_000);
    int body = TcpHeaderCodec.ENCODED_LENGTH;
    frame.putLong(body, 13_000);
    frame.putLong(body + 8, 7_100);
    int dimensions = body + 16;
    frame.putShort(dimensions, (short) 60);
    frame.putShort(dimensions + 2, (short) 1);
    int fill = dimensions + 4;
    frame.putLong(fill, clientOrderId);
    frame.putLong(fill + 8, orderId);
    frame.putLong(fill + 16, instrumentId);
    frame.putLong(fill + 24, matchId);
    frame.putLong(fill + 32, 25_000_000_000L);
    Decimal72Codec.put(frame, fill + 40, fillQuantity, -2);
    Decimal72Codec.put(frame, fill + 49, totalFilled, -2);
    frame.put(fill + 58, (byte) 1);
    frame.put(fill + 59, (byte) 0);
    int legs = fill + 60;
    frame.putShort(legs, (short) 34);
    frame.putShort(legs + 2, (short) 0);
    TcpHeaderCodec.zeroPadding(frame, 0, 116);
    return frame;
  }

  private static ByteBuffer liquidationOrderFilled(
      long sequence,
      long acknowledgment,
      long timestampNanos,
      long execId,
      long clientOrderId,
      long orderId,
      long instrumentId,
      long matchId,
      long priceMantissa,
      long fillQuantity,
      long totalFilled,
      int side,
      int flags) {
    ByteBuffer frame = frame(120);
    TcpHeaderCodec.encode(frame, 0, 0, 116, 300, 22, sequence, acknowledgment, timestampNanos);
    int body = TcpHeaderCodec.ENCODED_LENGTH;
    frame.putLong(body, timestampNanos);
    frame.putLong(body + 8, execId);
    int dimensions = body + 16;
    frame.putShort(dimensions, (short) 60);
    frame.putShort(dimensions + 2, (short) 1);
    int fill = dimensions + 4;
    frame.putLong(fill, clientOrderId);
    frame.putLong(fill + 8, orderId);
    frame.putLong(fill + 16, instrumentId);
    frame.putLong(fill + 24, matchId);
    frame.putLong(fill + 32, priceMantissa);
    Decimal72Codec.put(frame, fill + 40, fillQuantity, -2);
    Decimal72Codec.put(frame, fill + 49, totalFilled, -2);
    frame.put(fill + 58, (byte) side);
    frame.put(fill + 59, (byte) flags);
    int legs = fill + 60;
    frame.putShort(legs, (short) 34);
    frame.putShort(legs + 2, (short) 0);
    TcpHeaderCodec.zeroPadding(frame, 0, 116);
    return frame;
  }

  private static ByteBuffer mixedOrderFilled(
      long sequence,
      long acknowledgment,
      long timestampNanos,
      long execId,
      long clientOrderId,
      long clientOrderExchangeId,
      long clientInstrumentId,
      long clientMatchId,
      long clientFillQuantity,
      long clientTotalFilled,
      long liqClientOrderId,
      long liqOrderId,
      long liqInstrumentId,
      long liqMatchId,
      long liqPriceMantissa,
      long liqFillQuantity,
      long liqTotalFilled,
      int liqSide,
      int liqFlags) {
    int messageLength = 32 + 16 + 4 + 2 * 60 + 4;
    ByteBuffer frame = frame((messageLength + 7) & ~7);
    TcpHeaderCodec.encode(
        frame, 0, 0, messageLength, 300, 22, sequence, acknowledgment, timestampNanos);
    int body = TcpHeaderCodec.ENCODED_LENGTH;
    frame.putLong(body, timestampNanos);
    frame.putLong(body + 8, execId);
    int dimensions = body + 16;
    frame.putShort(dimensions, (short) 60);
    frame.putShort(dimensions + 2, (short) 2);
    int fill0 = dimensions + 4;
    frame.putLong(fill0, clientOrderId);
    frame.putLong(fill0 + 8, clientOrderExchangeId);
    frame.putLong(fill0 + 16, clientInstrumentId);
    frame.putLong(fill0 + 24, clientMatchId);
    frame.putLong(fill0 + 32, 25_000_000_000L);
    Decimal72Codec.put(frame, fill0 + 40, clientFillQuantity, -2);
    Decimal72Codec.put(frame, fill0 + 49, clientTotalFilled, -2);
    frame.put(fill0 + 58, (byte) 1);
    frame.put(fill0 + 59, (byte) 0);
    int fill1 = fill0 + 60;
    frame.putLong(fill1, liqClientOrderId);
    frame.putLong(fill1 + 8, liqOrderId);
    frame.putLong(fill1 + 16, liqInstrumentId);
    frame.putLong(fill1 + 24, liqMatchId);
    frame.putLong(fill1 + 32, liqPriceMantissa);
    Decimal72Codec.put(frame, fill1 + 40, liqFillQuantity, -2);
    Decimal72Codec.put(frame, fill1 + 49, liqTotalFilled, -2);
    frame.put(fill1 + 58, (byte) liqSide);
    frame.put(fill1 + 59, (byte) liqFlags);
    int legs = fill1 + 60;
    frame.putShort(legs, (short) 34);
    frame.putShort(legs + 2, (short) 0);
    TcpHeaderCodec.zeroPadding(frame, 0, messageLength);
    return frame;
  }

  private static ByteBuffer positionMoved(
      long sequence,
      long acknowledgment,
      long timestampNanos,
      long execId,
      long instrumentId,
      long matchId,
      long priceMantissa,
      long quantityMantissa,
      int quantityExponent,
      int side,
      int role,
      int reason) {
    ByteBuffer frame = frame(88);
    TcpHeaderCodec.encode(frame, 0, 0, 84, 330, 22, sequence, acknowledgment, timestampNanos);
    int body = TcpHeaderCodec.ENCODED_LENGTH;
    frame.putLong(body, timestampNanos);
    frame.putLong(body + 8, execId);
    frame.putLong(body + 16, instrumentId);
    frame.putLong(body + 24, matchId);
    frame.putLong(body + 32, priceMantissa);
    Decimal72Codec.put(frame, body + 40, quantityMantissa, quantityExponent);
    frame.put(body + 49, (byte) side);
    frame.put(body + 50, (byte) role);
    frame.put(body + 51, (byte) reason);
    TcpHeaderCodec.zeroPadding(frame, 0, 84);
    return frame;
  }

  private static ByteBuffer amendOrderResponse(
      long sequence,
      long acknowledgment,
      long clientOrderId,
      long correlationId,
      long orderId,
      long instrumentId,
      long quantity,
      long totalFilled,
      long matchId,
      long immediateFill) {
    int fillCount = immediateFill == 0 ? 0 : 1;
    int messageLength = 133 + fillCount * 25;
    ByteBuffer frame = frame((messageLength + 7) & ~7);
    TcpHeaderCodec.encode(
        frame, 0, 0, messageLength, 210, 5, sequence, acknowledgment, 14_000);
    int body = TcpHeaderCodec.ENCODED_LENGTH;
    frame.putLong(body, 14_000);
    frame.putLong(body + 8, 7_200);
    frame.putLong(body + 16, clientOrderId);
    frame.putLong(body + 24, correlationId);
    frame.putLong(body + 32, orderId);
    frame.putLong(body + 40, instrumentId);
    frame.putLong(body + 48, 26_000_000_000L);
    Decimal72Codec.put(frame, body + 56, quantity, -2);
    Decimal72Codec.put(frame, body + 65, totalFilled, -2);
    Decimal72Codec.put(frame, body + 74, quantity - totalFilled, -2);
    frame.putLong(body + 83, 13_999);
    frame.put(body + 91, (byte) 1);
    frame.put(body + 92, (byte) 0);
    int fills = body + 93;
    frame.putShort(fills, (short) 25);
    frame.putShort(fills + 2, (short) fillCount);
    int legs = fills + 4;
    if (fillCount != 0) {
      frame.putLong(legs, matchId);
      frame.putLong(legs + 8, 26_000_000_000L);
      Decimal72Codec.put(frame, legs + 16, immediateFill, -2);
      legs += 25;
    }
    frame.putShort(legs, (short) 34);
    frame.putShort(legs + 2, (short) 0);
    TcpHeaderCodec.zeroPadding(frame, 0, messageLength);
    return frame;
  }

  private static ByteBuffer cancelOrderResponse(
      long sequence,
      long acknowledgment,
      long clientOrderId,
      long correlationId,
      long orderId,
      long instrumentId,
      long quantity,
      long totalFilled) {
    ByteBuffer frame = frame(112);
    TcpHeaderCodec.encode(frame, 0, 0, 106, 220, 16, sequence, acknowledgment, 15_000);
    int body = TcpHeaderCodec.ENCODED_LENGTH;
    frame.putLong(body, 15_000);
    frame.putLong(body + 8, 7_300);
    frame.putLong(body + 16, clientOrderId);
    frame.putLong(body + 24, correlationId);
    frame.putLong(body + 32, orderId);
    frame.putLong(body + 40, instrumentId);
    frame.putLong(body + 48, 14_999);
    Decimal72Codec.put(frame, body + 56, quantity, -2);
    Decimal72Codec.put(frame, body + 65, totalFilled, -2);
    TcpHeaderCodec.zeroPadding(frame, 0, 106);
    return frame;
  }

  private static ByteBuffer massCancelResponse(
      long sequence, long acknowledgment, long correlationId, int count) {
    ByteBuffer frame = frame(72);
    TcpHeaderCodec.encode(frame, 0, 0, 68, 240, 0, sequence, acknowledgment, 16_000);
    int body = TcpHeaderCodec.ENCODED_LENGTH;
    frame.putLong(body, 16_000);
    frame.putLong(body + 8, 7_400);
    frame.putLong(body + 16, correlationId);
    frame.putLong(body + 24, 15_999);
    frame.putInt(body + 32, count);
    TcpHeaderCodec.zeroPadding(frame, 0, 68);
    return frame;
  }

  private static ByteBuffer amendReject(
      long sequence,
      long acknowledgment,
      long clientOrderId,
      long correlationId,
      long orderId,
      long instrumentId,
      int reason) {
    return orderReject(
        sequence, acknowledgment, 212, clientOrderId, correlationId, orderId, instrumentId, reason);
  }

  private static ByteBuffer cancelReject(
      long sequence,
      long acknowledgment,
      long clientOrderId,
      long correlationId,
      long orderId,
      long instrumentId,
      int reason) {
    return orderReject(
        sequence, acknowledgment, 222, clientOrderId, correlationId, orderId, instrumentId, reason);
  }

  private static ByteBuffer newOrderReject(
      long sequence,
      long acknowledgment,
      long clientOrderId,
      long correlationId,
      long orderId,
      long instrumentId,
      int reason) {
    return orderReject(
        sequence, acknowledgment, 202, clientOrderId, correlationId, orderId, instrumentId, reason);
  }

  private static ByteBuffer orderReject(
      long sequence,
      long acknowledgment,
      int templateId,
      long clientOrderId,
      long correlationId,
      long orderId,
      long instrumentId,
      int reason) {
    ByteBuffer frame = frame(88);
    int version = templateId == 222 ? 9 : 15;
    TcpHeaderCodec.encode(
        frame, 0, 0, 82, templateId, version, sequence, acknowledgment, 19_000);
    int body = TcpHeaderCodec.ENCODED_LENGTH;
    frame.putLong(body, 19_000);
    frame.putLong(body + 8, 7_700);
    frame.putLong(body + 16, clientOrderId);
    frame.putLong(body + 24, correlationId);
    frame.putLong(body + 32, orderId);
    frame.putLong(body + 40, instrumentId);
    frame.put(body + 48, (byte) reason);
    frame.put(body + 49, (byte) 0);
    TcpHeaderCodec.zeroPadding(frame, 0, 82);
    return frame;
  }

  private static ByteBuffer massCancelReject(
      long sequence, long acknowledgment, long correlationId, int reason) {
    ByteBuffer frame = frame(64);
    TcpHeaderCodec.encode(frame, 0, 0, 58, 242, 0, sequence, acknowledgment, 20_000);
    int body = TcpHeaderCodec.ENCODED_LENGTH;
    frame.putLong(body, 20_000);
    frame.putLong(body + 8, 7_800);
    frame.putLong(body + 16, correlationId);
    frame.put(body + 24, (byte) reason);
    frame.put(body + 25, (byte) 0);
    TcpHeaderCodec.zeroPadding(frame, 0, 58);
    return frame;
  }

  private static void assertContinuationFailsClosed(
      java.util.function.BiConsumer<ScriptedTransport, Long> scenario) throws Exception {
    MutableClock clock = new MutableClock();
    ScriptedTransport sideA = new ScriptedTransport();
    ScriptedTransport sideB = new ScriptedTransport();
    OpenOrderRecoveryCache recovery =
        new OpenOrderRecoveryCache(
            clock, OpenOrderRecoveryCache.MINIMUM_REFRESH_INTERVAL, List::of);
    try (StarbaseCredentials credentialsA = credentials('a');
        StarbaseCredentials credentialsB = credentials('b');
        StarbaseOrderEntryApi api =
            pairedApi(clock, credentialsA, credentialsB, recovery, sideA, sideB)) {
      api.setReferenceDataReady(true);
      api.start();
      await(() -> sideA.outboundCount() == 1 && sideB.outboundCount() == 1);
      sideA.enqueue(logonConfirmation(1, 1));
      sideB.enqueue(logonConfirmation(1, 1));
      await(() -> api.isReady(GatewaySide.A) && api.isReady(GatewaySide.B));
      long corr = api.newMarket(702, 501, 10, -2, true, 0, 0, 1, 0, 0, 0);
      await(() -> sideA.outboundCount() == 2);
      scenario.accept(sideA, corr);
      await(() -> !api.isReady());
    }
  }

  private static ByteBuffer newOrderResponseV24(
      long sequence,
      long acknowledgment,
      long timestampNanos,
      long clientOrderId,
      long correlationId,
      long orderId,
      long instrumentId,
      long quantity,
      long totalFilled,
      int status,
      int flags,
      int messageFlags,
      long matchId,
      long fillQuantity) {
    int fillCount = fillQuantity == 0 ? 0 : 1;
    int messageLength = 32 + 97 + 4 + fillCount * 25 + 4;
    ByteBuffer frame = frame((messageLength + 7) & ~7);
    TcpHeaderCodec.encode(
        frame, 0, 0, messageLength, 200, 24, sequence, acknowledgment, timestampNanos);
    int body = TcpHeaderCodec.ENCODED_LENGTH;
    frame.putLong(body, timestampNanos);
    frame.putLong(body + 8, 7_001);
    frame.putLong(body + 16, clientOrderId);
    frame.putLong(body + 24, correlationId);
    frame.putLong(body + 32, orderId);
    frame.putLong(body + 40, instrumentId);
    frame.putLong(body + 48, 25_000_000_000L);
    Decimal72Codec.put(frame, body + 56, quantity, -2);
    Decimal72Codec.put(frame, body + 65, totalFilled, -2);
    Decimal72Codec.put(frame, body + 74, quantity - totalFilled, -2);
    frame.putLong(body + 83, timestampNanos - 1);
    frame.put(body + 91, (byte) 1);
    frame.put(body + 92, (byte) status);
    frame.put(body + 93, (byte) 0);
    frame.putShort(body + 94, (short) flags);
    frame.put(body + 96, (byte) messageFlags);
    int fills = body + 97;
    frame.putShort(fills, (short) 25);
    frame.putShort(fills + 2, (short) fillCount);
    int legs = fills + 4;
    if (fillCount != 0) {
      frame.putLong(legs, matchId);
      frame.putLong(legs + 8, 25_000_000_000L);
      Decimal72Codec.put(frame, legs + 16, fillQuantity, -2);
      legs += 25;
    }
    frame.putShort(legs, (short) 34);
    frame.putShort(legs + 2, (short) 0);
    TcpHeaderCodec.zeroPadding(frame, 0, messageLength);
    return frame;
  }

  private static ByteBuffer amendOrderResponseV24(
      long sequence,
      long acknowledgment,
      long timestampNanos,
      long clientOrderId,
      long correlationId,
      long orderId,
      long instrumentId,
      long quantity,
      long totalFilled,
      int status,
      int messageFlags,
      long matchId,
      long immediateFill) {
    int fillCount = immediateFill == 0 ? 0 : 1;
    int messageLength = 32 + 94 + 4 + fillCount * 25 + 4;
    ByteBuffer frame = frame((messageLength + 7) & ~7);
    TcpHeaderCodec.encode(
        frame, 0, 0, messageLength, 210, 24, sequence, acknowledgment, timestampNanos);
    int body = TcpHeaderCodec.ENCODED_LENGTH;
    frame.putLong(body, timestampNanos);
    frame.putLong(body + 8, 7_200);
    frame.putLong(body + 16, clientOrderId);
    frame.putLong(body + 24, correlationId);
    frame.putLong(body + 32, orderId);
    frame.putLong(body + 40, instrumentId);
    frame.putLong(body + 48, 26_000_000_000L);
    Decimal72Codec.put(frame, body + 56, quantity, -2);
    Decimal72Codec.put(frame, body + 65, totalFilled, -2);
    Decimal72Codec.put(frame, body + 74, quantity - totalFilled, -2);
    frame.putLong(body + 83, timestampNanos - 1);
    frame.put(body + 91, (byte) status);
    frame.put(body + 92, (byte) 0);
    frame.put(body + 93, (byte) messageFlags);
    int fills = body + 94;
    frame.putShort(fills, (short) 25);
    frame.putShort(fills + 2, (short) fillCount);
    int legs = fills + 4;
    if (fillCount != 0) {
      frame.putLong(legs, matchId);
      frame.putLong(legs + 8, 26_000_000_000L);
      Decimal72Codec.put(frame, legs + 16, immediateFill, -2);
      legs += 25;
    }
    frame.putShort(legs, (short) 34);
    frame.putShort(legs + 2, (short) 0);
    TcpHeaderCodec.zeroPadding(frame, 0, messageLength);
    return frame;
  }

  private static ByteBuffer orderPlacedV24(
      long sequence,
      long acknowledgment,
      long timestampNanos,
      long clientOrderId,
      long correlationId,
      long orderId,
      long instrumentId,
      long quantity,
      long totalFilled,
      int status,
      int messageFlags,
      long matchId,
      long fillQuantity) {
    int fillCount = fillQuantity == 0 ? 0 : 1;
    int messageLength = 32 + 89 + 4 + fillCount * 25 + 4;
    ByteBuffer frame = frame((messageLength + 7) & ~7);
    TcpHeaderCodec.encode(
        frame, 0, 0, messageLength, 312, 24, sequence, acknowledgment, timestampNanos);
    int body = TcpHeaderCodec.ENCODED_LENGTH;
    frame.putLong(body, timestampNanos);
    frame.putLong(body + 8, 7_500);
    frame.putLong(body + 16, clientOrderId);
    frame.putLong(body + 24, orderId);
    frame.putLong(body + 32, instrumentId);
    frame.putLong(body + 40, 26_000_000_000L);
    Decimal72Codec.put(frame, body + 48, quantity, -2);
    Decimal72Codec.put(frame, body + 57, totalFilled, -2);
    Decimal72Codec.put(frame, body + 66, quantity - totalFilled, -2);
    frame.put(body + 75, (byte) status);
    frame.put(body + 76, (byte) (status == 3 ? 2 : 0));
    frame.put(body + 77, (byte) 0);
    frame.put(body + 78, (byte) 0);
    frame.put(body + 79, (byte) 0);
    frame.putLong(body + 80, correlationId);
    frame.put(body + 88, (byte) messageFlags);
    int fills = body + 89;
    frame.putShort(fills, (short) 25);
    frame.putShort(fills + 2, (short) fillCount);
    int legs = fills + 4;
    if (fillCount != 0) {
      frame.putLong(legs, matchId);
      frame.putLong(legs + 8, 26_000_000_000L);
      Decimal72Codec.put(frame, legs + 16, fillQuantity, -2);
      legs += 25;
    }
    frame.putShort(legs, (short) 34);
    frame.putShort(legs + 2, (short) 0);
    TcpHeaderCodec.zeroPadding(frame, 0, messageLength);
    return frame;
  }

  private static ByteBuffer orderFillsContinued(
      long sequence,
      long acknowledgment,
      long timestampNanos,
      long clientOrderId,
      long correlationId,
      long orderId,
      long instrumentId,
      int messageFlags,
      long matchId,
      long fillQuantity) {
    int messageLength = 32 + 49 + 4 + 25 + 4;
    ByteBuffer frame = frame((messageLength + 7) & ~7);
    TcpHeaderCodec.encode(
        frame, 0, 0, messageLength, OrderFillsContinuedDecoder.TEMPLATE_ID, 24, sequence, acknowledgment, timestampNanos);
    int body = TcpHeaderCodec.ENCODED_LENGTH;
    frame.putLong(body, timestampNanos);
    frame.putLong(body + 8, 7_550);
    frame.putLong(body + 16, clientOrderId);
    frame.putLong(body + 24, correlationId);
    frame.putLong(body + 32, orderId);
    frame.putLong(body + 40, instrumentId);
    frame.put(body + 48, (byte) messageFlags);
    int fills = body + 49;
    frame.putShort(fills, (short) 25);
    frame.putShort(fills + 2, (short) 1);
    int fill = fills + 4;
    frame.putLong(fill, matchId);
    frame.putLong(fill + 8, 25_000_000_000L);
    Decimal72Codec.put(frame, fill + 16, fillQuantity, -2);
    int legs = fill + 25;
    frame.putShort(legs, (short) 34);
    frame.putShort(legs + 2, (short) 0);
    TcpHeaderCodec.zeroPadding(frame, 0, messageLength);
    return frame;
  }

  private static ByteBuffer ordersCanceledV25(
      long sequence,
      long acknowledgment,
      long clientOrderId,
      long orderId,
      long instrumentId,
      long totalFilled,
      long cancelCorrelationId,
      int cancelApiKeyId) {
    ByteBuffer frame = frame(104);
    TcpHeaderCodec.encode(frame, 0, 0, 100, 310, 25, sequence, acknowledgment, 18_500);
    int body = TcpHeaderCodec.ENCODED_LENGTH;
    frame.putLong(body, 18_500);
    frame.putLong(body + 8, 7_650);
    frame.put(body + 16, (byte) 1);
    frame.putLong(body + 17, cancelCorrelationId);
    frame.putInt(body + 25, cancelApiKeyId);
    int dimensions = body + 29;
    frame.putShort(dimensions, (short) 35);
    frame.putShort(dimensions + 2, (short) 1);
    int order = dimensions + 4;
    frame.putLong(order, clientOrderId);
    frame.putLong(order + 8, orderId);
    frame.putLong(order + 16, instrumentId);
    Decimal72Codec.put(frame, order + 24, totalFilled, -2);
    frame.put(order + 33, (byte) 12);
    frame.put(order + 34, (byte) 0);
    TcpHeaderCodec.zeroPadding(frame, 0, 100);
    return frame;
  }

  private static ByteBuffer frame(int capacity) {
    return ByteBuffer.allocate(capacity).order(ByteOrder.LITTLE_ENDIAN);
  }

  private static StarbaseOpenOrder openOrder(long orderId) {
    return new StarbaseOpenOrder(
        orderId,
        "BTC-PERPETUAL",
        StarbaseOrderSide.BUY,
        BigDecimal.ONE,
        BigDecimal.ONE,
        BigDecimal.ZERO,
        BigDecimal.ZERO,
        StarbaseRestOrderState.OPEN,
        StarbaseRestOrderType.LIMIT,
        StarbaseTimeInForce.GTC,
        false,
        false,
        false,
        1L,
        1L,
        null,
        true,
        null,
        null,
        BigDecimal.ZERO,
        501,
        ProductGroup.BTC);
  }

  private static void await(Check check) throws Exception {
    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
    while (!check.test() && System.nanoTime() < deadline) {
      Thread.onSpinWait();
    }
    assertTrue(check.test(), "condition was not reached before timeout");
  }

  @FunctionalInterface
  private interface Check {
    boolean test();
  }

  private static final class MutableClock implements NanoClock {
    private volatile long now;

    @Override
    public long nanoTime() {
      return now;
    }
  }

  private static final class ScriptedTransport implements OrderEntryDuplexTransport {
    private final ArrayDeque<byte[]> inbound = new ArrayDeque<>();
    private final ArrayList<byte[]> outbound = new ArrayList<>();
    private boolean opened;
    private boolean closed;
    private boolean failNextWrite;
    private boolean discardWrites;
    private int readInvocationCount;

    @Override
    public synchronized void open() {
      opened = true;
      notifyAll();
    }

    @Override
    public synchronized int read(ByteBuffer buffer) {
      readInvocationCount++;
      while (inbound.isEmpty() && !closed) {
        try {
          wait();
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          return -1;
        }
      }
      if (closed) {
        return -1;
      }
      byte[] frame = inbound.removeFirst();
      for (int index = 0; index < frame.length; index++) {
        buffer.put(index, frame[index]);
      }
      return frame.length;
    }

    @Override
    public synchronized int write(ByteBuffer buffer, int offset, int length) {
      if (!opened || closed) {
        throw new IllegalStateException("scripted transport is not open");
      }
      if (failNextWrite) {
        failNextWrite = false;
        throw new IllegalStateException("ambiguous scripted write failure");
      }
      if (discardWrites) {
        return length;
      }
      byte[] frame = new byte[length];
      for (int index = 0; index < length; index++) {
        frame[index] = buffer.get(offset + index);
      }
      outbound.add(frame);
      notifyAll();
      return length;
    }

    synchronized void enqueue(ByteBuffer frame) {
      int length = TcpHeaderCodec.validateFrame(frame, 0);
      byte[] bytes = new byte[length];
      for (int index = 0; index < length; index++) {
        bytes[index] = frame.get(index);
      }
      inbound.addLast(bytes);
      notifyAll();
    }

    synchronized int outboundCount() {
      return outbound.size();
    }

    synchronized int readInvocationCount() {
      return readInvocationCount;
    }

    synchronized ByteBuffer outboundFrame(int index) {
      return ByteBuffer.wrap(outbound.get(index)).order(ByteOrder.LITTLE_ENDIAN);
    }

    synchronized int outboundTemplateCount(int templateId) {
      int count = 0;
      for (byte[] frame : outbound) {
        ByteBuffer wrapped = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN);
        if (TcpHeaderCodec.messageTypeId(wrapped, 0) == templateId) {
          count++;
        }
      }
      return count;
    }

    synchronized boolean isClosed() {
      return closed;
    }

    synchronized void endInput() {
      closed = true;
      notifyAll();
    }

    synchronized void failNextWrite() {
      failNextWrite = true;
    }

    synchronized void discardWrites() {
      discardWrites = true;
    }

    @Override
    public synchronized void close() {
      closed = true;
      notifyAll();
    }
  }

  private static final class ScriptedTransportFactory
      implements Function<StarbaseOrderEntryContext, OrderEntryDuplexTransport> {
    private final ArrayDeque<ScriptedTransport> sideA = new ArrayDeque<>();
    private final ScriptedTransport sideB;

    private ScriptedTransportFactory(
        ScriptedTransport firstA, ScriptedTransport secondA, ScriptedTransport sideB) {
      sideA.add(firstA);
      sideA.add(secondA);
      this.sideB = sideB;
    }

    private static ScriptedTransportFactory forSideA(
        ScriptedTransport sideB, ScriptedTransport... sideATransports) {
      ScriptedTransportFactory factory = new ScriptedTransportFactory(sideB);
      for (ScriptedTransport transport : sideATransports) {
        factory.sideA.add(transport);
      }
      return factory;
    }

    private ScriptedTransportFactory(ScriptedTransport sideB) {
      this.sideB = sideB;
    }

    @Override
    public synchronized OrderEntryDuplexTransport apply(StarbaseOrderEntryContext context) {
      if (context.gatewaySide() == GatewaySide.B) {
        return sideB;
      }
      if (sideA.isEmpty()) {
        throw new IllegalStateException("no scripted A transport remains");
      }
      return sideA.removeFirst();
    }
  }
}
