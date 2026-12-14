package io.contek.invoker.deribit.starbase.codec.orderentry;

import static io.contek.invoker.deribit.starbase.testutil.TestAssertions.assertEquals;
import static io.contek.invoker.deribit.starbase.testutil.TestAssertions.assertFalse;
import static io.contek.invoker.deribit.starbase.testutil.TestAssertions.assertThrows;
import static io.contek.invoker.deribit.starbase.testutil.TestAssertions.assertTrue;

import com.sun.management.ThreadMXBean;
import io.contek.invoker.deribit.starbase.codec.common.Decimal72Codec;
import io.contek.invoker.deribit.starbase.codec.common.TcpHeaderCodec;
import io.contek.invoker.deribit.starbase.common.StarbaseProtocolException;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public final class OrderLifecycleCodecsTest {

  private static volatile long sink;

  public void testSubsequentFillPinsEveryExactFieldAndGroupBoundary() {
    ByteBuffer frame = ByteBuffer.allocateDirect(160).order(ByteOrder.LITTLE_ENDIAN);
    TcpHeaderCodec.encode(frame, 0, 0, 116, 300, 11, 20L, 19L, 100L);
    int body = 32;
    frame.putLong(body, 1001L);
    frame.putLong(body + 8, 1002L);
    int fills = body + 16;
    frame.putShort(fills, (short) 60);
    frame.putShort(fills + 2, (short) 1);
    int fill = fills + 4;
    frame.putLong(fill, 2001L);
    frame.putLong(fill + 8, 2002L);
    frame.putLong(fill + 16, 2003L);
    frame.putLong(fill + 24, 2004L);
    frame.putLong(fill + 32, 199_000_000L);
    Decimal72Codec.put(frame, fill + 40, 3L, -2);
    Decimal72Codec.put(frame, fill + 49, 7L, -2);
    frame.put(fill + 58, (byte) -1);
    frame.put(fill + 59, (byte) 3);
    int legs = fill + 60;
    frame.putShort(legs, (short) 34);
    frame.putShort(legs + 2, (short) 0);
    TcpHeaderCodec.zeroPadding(frame, 0, 116);

    OrderFilledDecoder.validate(frame, 0);
    assertEquals(1001L, OrderFilledDecoder.timestampNanos(frame, 0));
    assertEquals(1002L, OrderFilledDecoder.execId(frame, 0));
    assertEquals(1, OrderFilledDecoder.fillCount(frame, 0));
    assertEquals(2001L, OrderFilledDecoder.clientOrderId(frame, 0, 0));
    assertEquals(2002L, OrderFilledDecoder.orderId(frame, 0, 0));
    assertEquals(2003L, OrderFilledDecoder.instrumentId(frame, 0, 0));
    assertEquals(2004L, OrderFilledDecoder.matchId(frame, 0, 0));
    assertEquals(199_000_000L, OrderFilledDecoder.priceMantissa(frame, 0, 0));
    assertEquals(3L, OrderFilledDecoder.fillQuantityMantissa(frame, 0, 0));
    assertEquals(-2, OrderFilledDecoder.fillQuantityExponent(frame, 0, 0));
    assertEquals(7L, OrderFilledDecoder.totalFilledMantissa(frame, 0, 0));
    assertEquals(-1, OrderFilledDecoder.side(frame, 0, 0));
    assertEquals(3, OrderFilledDecoder.flags(frame, 0, 0));
    assertFalse(OrderFilledDecoder.isLiquidation(frame, 0, 0));
    assertEquals(0, OrderFilledDecoder.legCount(frame, 0));
    assertEquals(120, TcpHeaderCodec.validateFrame(frame, 0));
  }

  public void testVersionTwentyTwoOrderFilledAcceptsLiquidationFlagOnlyAtV22AndAbove() {
    ByteBuffer v22 = orderFilledFrame();
    v22.putShort(TcpHeaderCodec.VERSION_OFFSET, (short) 22);
    v22.put(52 + 59, (byte) (OrderFilledDecoder.FLAG_IS_LIQUIDATION | 2));
    OrderFilledDecoder.validate(v22, 0);
    assertTrue(OrderFilledDecoder.isLiquidation(v22, 0, 0));
    assertEquals(6, OrderFilledDecoder.flags(v22, 0, 0));

    v22.put(52 + 59, (byte) 8);
    assertThrows(StarbaseProtocolException.class, () -> OrderFilledDecoder.validate(v22, 0));

    ByteBuffer legacy = orderFilledFrame();
    legacy.putShort(TcpHeaderCodec.VERSION_OFFSET, (short) 21);
    legacy.put(52 + 59, (byte) OrderFilledDecoder.FLAG_IS_LIQUIDATION);
    assertThrows(StarbaseProtocolException.class, () -> OrderFilledDecoder.validate(legacy, 0));
  }

  public void testMultipartCancellationPinsOrderStateReasonAndQuoteFlag() {
    ByteBuffer frame = ByteBuffer.allocateDirect(128).order(ByteOrder.LITTLE_ENDIAN);
    TcpHeaderCodec.encode(frame, 0, 0, 88, 310, 11, 21L, 20L, 101L);
    int body = 32;
    frame.putLong(body, 3001L);
    frame.putLong(body + 8, 3002L);
    frame.put(body + 16, (byte) 1);
    int orders = body + 17;
    frame.putShort(orders, (short) 35);
    frame.putShort(orders + 2, (short) 1);
    int order = orders + 4;
    frame.putLong(order, 4001L);
    frame.putLong(order + 8, 4002L);
    frame.putLong(order + 16, 4003L);
    Decimal72Codec.put(frame, order + 24, 5L, -2);
    frame.put(order + 33, (byte) 17);
    frame.put(order + 34, (byte) 1);

    OrdersCanceledDecoder.validate(frame, 0);
    assertEquals(3001L, OrdersCanceledDecoder.timestampNanos(frame, 0));
    assertEquals(3002L, OrdersCanceledDecoder.execId(frame, 0));
    assertEquals(1, OrdersCanceledDecoder.multiPartFlags(frame, 0));
    assertEquals(1, OrdersCanceledDecoder.orderCount(frame, 0));
    assertEquals(4001L, OrdersCanceledDecoder.clientOrderId(frame, 0, 0));
    assertEquals(4002L, OrdersCanceledDecoder.orderId(frame, 0, 0));
    assertEquals(4003L, OrdersCanceledDecoder.instrumentId(frame, 0, 0));
    assertEquals(5L, OrdersCanceledDecoder.totalFilledMantissa(frame, 0, 0));
    assertEquals(-2, OrdersCanceledDecoder.totalFilledExponent(frame, 0, 0));
    assertEquals(17, OrdersCanceledDecoder.cancelReason(frame, 0, 0));
    assertEquals(1, OrdersCanceledDecoder.flags(frame, 0, 0));
    assertFalse(OrdersCanceledDecoder.hasCancelSource(frame, 0));
    assertTrue(OrdersCanceledDecoder.isCancelCorrelationIdNull(frame, 0));
    assertTrue(OrdersCanceledDecoder.isCancelApiKeyIdNull(frame, 0));
    assertThrows(
        StarbaseProtocolException.class, () -> OrdersCanceledDecoder.cancelCorrelationId(frame, 0));
    assertThrows(
        StarbaseProtocolException.class, () -> OrdersCanceledDecoder.cancelApiKeyId(frame, 0));
  }

  public void testVersionTwentyFiveOrdersCanceledPinsCancelSourceFieldsAndOptionalNulls() {
    ByteBuffer frame = canceledV25Frame(55_001L, 42);
    assertEquals(100, TcpHeaderCodec.messageLength(frame, 0));
    OrdersCanceledDecoder.validate(frame, 0);
    assertTrue(OrdersCanceledDecoder.hasCancelSource(frame, 0));
    assertFalse(OrdersCanceledDecoder.isCancelCorrelationIdNull(frame, 0));
    assertFalse(OrdersCanceledDecoder.isCancelApiKeyIdNull(frame, 0));
    assertEquals(55_001L, OrdersCanceledDecoder.cancelCorrelationId(frame, 0));
    assertEquals(42, OrdersCanceledDecoder.cancelApiKeyId(frame, 0));
    assertEquals(1, OrdersCanceledDecoder.orderCount(frame, 0));
    assertEquals(4001L, OrdersCanceledDecoder.clientOrderId(frame, 0, 0));
    assertEquals(4002L, OrdersCanceledDecoder.orderId(frame, 0, 0));
    assertEquals(12, OrdersCanceledDecoder.cancelReason(frame, 0, 0));
    assertEquals(104, TcpHeaderCodec.validateFrame(frame, 0));

    ByteBuffer nulls =
        canceledV25Frame(
            OrdersCanceledDecoder.NULL_CANCEL_CORRELATION_ID,
            OrdersCanceledDecoder.NULL_CANCEL_API_KEY_ID);
    OrdersCanceledDecoder.validate(nulls, 0);
    assertTrue(OrdersCanceledDecoder.hasCancelSource(nulls, 0));
    assertTrue(OrdersCanceledDecoder.isCancelCorrelationIdNull(nulls, 0));
    assertTrue(OrdersCanceledDecoder.isCancelApiKeyIdNull(nulls, 0));

    ByteBuffer legacyAt25 = canceledFrame();
    legacyAt25.putShort(TcpHeaderCodec.VERSION_OFFSET, (short) 25);
    assertThrows(
        StarbaseProtocolException.class, () -> OrdersCanceledDecoder.validate(legacyAt25, 0));

    ByteBuffer v25At24 = canceledV25Frame(55_001L, 42);
    v25At24.putShort(TcpHeaderCodec.VERSION_OFFSET, (short) 24);
    assertThrows(
        StarbaseProtocolException.class, () -> OrdersCanceledDecoder.validate(v25At24, 0));
  }

  public void testSpeedBumpedOrderPlacedPinsCorrelationStateAndEmptyGroups() {
    ByteBuffer frame = orderPlacedFrame();

    OrderPlacedDecoder.validate(frame, 0);
    assertEquals(5001L, OrderPlacedDecoder.timestampNanos(frame, 0));
    assertEquals(5003L, OrderPlacedDecoder.clientOrderId(frame, 0));
    assertEquals(5004L, OrderPlacedDecoder.orderId(frame, 0));
    assertEquals(5005L, OrderPlacedDecoder.instrumentId(frame, 0));
    assertEquals(210_000_000L, OrderPlacedDecoder.priceMantissa(frame, 0));
    assertEquals(10L, OrderPlacedDecoder.quantityMantissa(frame, 0));
    assertEquals(2L, OrderPlacedDecoder.totalFilledMantissa(frame, 0));
    assertEquals(8L, OrderPlacedDecoder.visibleQuantityMantissa(frame, 0));
    assertEquals(1, OrderPlacedDecoder.status(frame, 0));
    assertEquals(0, OrderPlacedDecoder.cancelReason(frame, 0));
    assertEquals(5006L, OrderPlacedDecoder.correlationId(frame, 0));
    assertFalse(OrderPlacedDecoder.hasMessageFlags(frame, 0));
    assertTrue(OrderPlacedDecoder.isLastMessage(frame, 0));
    assertThrows(
        StarbaseProtocolException.class, () -> OrderPlacedDecoder.messageFlags(frame, 0));
    assertEquals(0, OrderPlacedDecoder.fillCount(frame, 0));
    assertEquals(0, OrderPlacedDecoder.legCount(frame, 0));
  }

  public void testVersionTwentyFourOrderPlacedPinsMessageFlagsBeforeGroups() {
    ByteBuffer v24 = orderPlacedV24Frame(24, 0);
    assertEquals(129, TcpHeaderCodec.messageLength(v24, 0));
    OrderPlacedDecoder.validate(v24, 0);
    assertTrue(OrderPlacedDecoder.hasMessageFlags(v24, 0));
    assertEquals(0, OrderPlacedDecoder.messageFlags(v24, 0));
    assertFalse(OrderPlacedDecoder.isLastMessage(v24, 0));
    assertEquals(5006L, OrderPlacedDecoder.correlationId(v24, 0));
    assertEquals(0, OrderPlacedDecoder.fillCount(v24, 0));
    assertEquals(0, OrderPlacedDecoder.legCount(v24, 0));
    assertEquals(136, TcpHeaderCodec.validateFrame(v24, 0));

    ByteBuffer last = orderPlacedV24Frame(25, OrderPlacedDecoder.FLAG_IS_LAST_MESSAGE);
    OrderPlacedDecoder.validate(last, 0);
    assertTrue(OrderPlacedDecoder.isLastMessage(last, 0));

    ByteBuffer reserved = orderPlacedV24Frame(24, 0x02);
    assertThrows(StarbaseProtocolException.class, () -> OrderPlacedDecoder.validate(reserved, 0));

    ByteBuffer legacyAt24 = orderPlacedFrame();
    legacyAt24.putShort(TcpHeaderCodec.VERSION_OFFSET, (short) 24);
    assertThrows(
        StarbaseProtocolException.class, () -> OrderPlacedDecoder.validate(legacyAt24, 0));
  }

  public void testOrderFillsContinuedPinsEveryExactFieldGroupsAndVersionFloor() {
    ByteBuffer frame = orderFillsContinuedFrame(24, OrderFillsContinuedDecoder.FLAG_IS_LAST_MESSAGE);
    assertEquals(148, TcpHeaderCodec.messageLength(frame, 0));
    OrderFillsContinuedDecoder.validate(frame, 0);
    assertEquals(7001L, OrderFillsContinuedDecoder.timestampNanos(frame, 0));
    assertEquals(7002L, OrderFillsContinuedDecoder.execId(frame, 0));
    assertEquals(7003L, OrderFillsContinuedDecoder.clientOrderId(frame, 0));
    assertEquals(7004L, OrderFillsContinuedDecoder.correlationId(frame, 0));
    assertEquals(7005L, OrderFillsContinuedDecoder.orderId(frame, 0));
    assertEquals(7006L, OrderFillsContinuedDecoder.instrumentId(frame, 0));
    assertEquals(1, OrderFillsContinuedDecoder.messageFlags(frame, 0));
    assertTrue(OrderFillsContinuedDecoder.isLastMessage(frame, 0));
    assertEquals(1, OrderFillsContinuedDecoder.fillCount(frame, 0));
    assertEquals(8001L, OrderFillsContinuedDecoder.fillMatchId(frame, 0, 0));
    assertEquals(199_000_000L, OrderFillsContinuedDecoder.fillPriceMantissa(frame, 0, 0));
    assertEquals(4L, OrderFillsContinuedDecoder.fillQuantityMantissa(frame, 0, 0));
    assertEquals(-2, OrderFillsContinuedDecoder.fillQuantityExponent(frame, 0, 0));
    assertEquals(1, OrderFillsContinuedDecoder.legCount(frame, 0));
    assertEquals(9001L, OrderFillsContinuedDecoder.legMatchId(frame, 0, 0));
    assertEquals(9002L, OrderFillsContinuedDecoder.legInstrumentId(frame, 0, 0));
    assertEquals(-10_000_000L, OrderFillsContinuedDecoder.legPriceMantissa(frame, 0, 0));
    assertEquals(8L, OrderFillsContinuedDecoder.legQuantityMantissa(frame, 0, 0));
    assertEquals(-3, OrderFillsContinuedDecoder.legQuantityExponent(frame, 0, 0));
    assertEquals(-1, OrderFillsContinuedDecoder.legSide(frame, 0, 0));
    assertEquals(152, TcpHeaderCodec.validateFrame(frame, 0));

    ByteBuffer shifted = ByteBuffer.allocateDirect(160).order(ByteOrder.LITTLE_ENDIAN);
    for (int index = 0; index < 152; index++) {
      shifted.put(3 + index, frame.get(index));
    }
    OrderFillsContinuedDecoder.validate(shifted, 3);
    assertEquals(8001L, OrderFillsContinuedDecoder.fillMatchId(shifted, 3, 0));

    ByteBuffer v23 = orderFillsContinuedFrame(23, 1);
    assertThrows(StarbaseProtocolException.class, () -> OrderFillsContinuedDecoder.validate(v23, 0));

    ByteBuffer reserved = orderFillsContinuedFrame(24, 2);
    assertThrows(
        StarbaseProtocolException.class, () -> OrderFillsContinuedDecoder.validate(reserved, 0));

    ByteBuffer nullOrderId = orderFillsContinuedFrame(24, 1);
    nullOrderId.putLong(32 + 32, Long.MIN_VALUE);
    assertThrows(
        StarbaseProtocolException.class, () -> OrderFillsContinuedDecoder.validate(nullOrderId, 0));

    ByteBuffer zeroFillQty = orderFillsContinuedFrame(24, 1);
    Decimal72Codec.put(zeroFillQty, 32 + 49 + 4 + 16, 0L, -2);
    assertThrows(
        StarbaseProtocolException.class, () -> OrderFillsContinuedDecoder.validate(zeroFillQty, 0));
  }

  public void testPositionMovedPinsEveryExactFieldOffsetAndVersionFloor() {
    ByteBuffer frame = positionMovedFrame(22);

    PositionMovedDecoder.validate(frame, 0);
    assertEquals(6001L, PositionMovedDecoder.timestampNanos(frame, 0));
    assertEquals(6002L, PositionMovedDecoder.execId(frame, 0));
    assertEquals(6003L, PositionMovedDecoder.instrumentId(frame, 0));
    assertEquals(6004L, PositionMovedDecoder.matchId(frame, 0));
    assertEquals(42_500_000_000_000L, PositionMovedDecoder.priceMantissa(frame, 0));
    assertEquals(15L, PositionMovedDecoder.quantityMantissa(frame, 0));
    assertEquals(-2, PositionMovedDecoder.quantityExponent(frame, 0));
    assertEquals(PositionMovedDecoder.SIDE_SELL, PositionMovedDecoder.side(frame, 0));
    assertEquals(PositionMovedDecoder.ROLE_TAKER, PositionMovedDecoder.role(frame, 0));
    assertEquals(PositionMovedDecoder.REASON_LSP, PositionMovedDecoder.reason(frame, 0));
    assertEquals(88, TcpHeaderCodec.validateFrame(frame, 0));

    ByteBuffer makerAdl = positionMovedFrame(23);
    makerAdl.put(32 + 49, (byte) PositionMovedDecoder.SIDE_BUY);
    makerAdl.put(32 + 50, (byte) PositionMovedDecoder.ROLE_MAKER);
    makerAdl.put(32 + 51, (byte) PositionMovedDecoder.REASON_ADL);
    PositionMovedDecoder.validate(makerAdl, 0);
    assertEquals(PositionMovedDecoder.SIDE_BUY, PositionMovedDecoder.side(makerAdl, 0));
    assertEquals(PositionMovedDecoder.ROLE_MAKER, PositionMovedDecoder.role(makerAdl, 0));
    assertEquals(PositionMovedDecoder.REASON_ADL, PositionMovedDecoder.reason(makerAdl, 0));

    ByteBuffer shifted = ByteBuffer.allocateDirect(96).order(ByteOrder.LITTLE_ENDIAN);
    for (int i = 0; i < 88; i++) {
      shifted.put(5 + i, frame.get(i));
    }
    PositionMovedDecoder.validate(shifted, 5);
    assertEquals(6004L, PositionMovedDecoder.matchId(shifted, 5));
    assertEquals(15L, PositionMovedDecoder.quantityMantissa(shifted, 5));
  }

  public void testPositionMovedCorruptFieldsVersionLengthAndPaddingFailClosed() {
    ByteBuffer tooOld = positionMovedFrame(21);
    assertThrows(StarbaseProtocolException.class, () -> PositionMovedDecoder.validate(tooOld, 0));

    ByteBuffer wrongLength = positionMovedFrame(22);
    wrongLength.putShort(TcpHeaderCodec.MESSAGE_LENGTH_OFFSET, (short) 83);
    assertThrows(
        StarbaseProtocolException.class, () -> PositionMovedDecoder.validate(wrongLength, 0));

    ByteBuffer badPadding = positionMovedFrame(22);
    badPadding.put(84, (byte) 1);
    assertThrows(
        StarbaseProtocolException.class, () -> PositionMovedDecoder.validate(badPadding, 0));

    ByteBuffer nullTimestamp = positionMovedFrame(22);
    nullTimestamp.putLong(32, Long.MIN_VALUE);
    assertThrows(
        StarbaseProtocolException.class, () -> PositionMovedDecoder.validate(nullTimestamp, 0));

    ByteBuffer nullExecId = positionMovedFrame(22);
    nullExecId.putLong(32 + 8, Long.MIN_VALUE);
    assertThrows(
        StarbaseProtocolException.class, () -> PositionMovedDecoder.validate(nullExecId, 0));

    ByteBuffer nullInstrument = positionMovedFrame(22);
    nullInstrument.putLong(32 + 16, Long.MIN_VALUE);
    assertThrows(
        StarbaseProtocolException.class, () -> PositionMovedDecoder.validate(nullInstrument, 0));

    ByteBuffer nullMatch = positionMovedFrame(22);
    nullMatch.putLong(32 + 24, Long.MIN_VALUE);
    assertThrows(
        StarbaseProtocolException.class, () -> PositionMovedDecoder.validate(nullMatch, 0));

    ByteBuffer nullPrice = positionMovedFrame(22);
    nullPrice.putLong(32 + 32, Long.MIN_VALUE);
    assertThrows(
        StarbaseProtocolException.class, () -> PositionMovedDecoder.validate(nullPrice, 0));

    ByteBuffer zeroQty = positionMovedFrame(22);
    Decimal72Codec.put(zeroQty, 32 + 40, 0L, -2);
    assertThrows(StarbaseProtocolException.class, () -> PositionMovedDecoder.validate(zeroQty, 0));

    ByteBuffer badSide = positionMovedFrame(22);
    badSide.put(32 + 49, (byte) 0);
    assertThrows(StarbaseProtocolException.class, () -> PositionMovedDecoder.validate(badSide, 0));

    ByteBuffer badRole = positionMovedFrame(22);
    badRole.put(32 + 50, (byte) 3);
    assertThrows(StarbaseProtocolException.class, () -> PositionMovedDecoder.validate(badRole, 0));

    ByteBuffer badReason = positionMovedFrame(22);
    badReason.put(32 + 51, (byte) 0);
    assertThrows(
        StarbaseProtocolException.class, () -> PositionMovedDecoder.validate(badReason, 0));
  }

  public void testCorruptGroupFlagsPaddingEnumsAndQuantitiesFailClosed() {
    ByteBuffer filled = orderFilledFrame();
    filled.putShort(32 + 16, (short) 59);
    assertThrows(StarbaseProtocolException.class, () -> OrderFilledDecoder.validate(filled, 0));

    ByteBuffer canceled = canceledFrame();
    canceled.put(32 + 16, (byte) 2);
    assertThrows(
        StarbaseProtocolException.class, () -> OrdersCanceledDecoder.validate(canceled, 0));

    ByteBuffer placed = orderPlacedFrame();
    placed.put(32 + 77, (byte) 1);
    assertThrows(StarbaseProtocolException.class, () -> OrderPlacedDecoder.validate(placed, 0));
  }

  public void testValidLifecycleDecodeAllocatesNothingAfterWarmup() {
    ByteBuffer filled = orderFilledFrame();
    ByteBuffer canceled = canceledFrame();
    ByteBuffer canceledV25 = canceledV25Frame(55_001L, 42);
    ByteBuffer placed = orderPlacedFrame();
    ByteBuffer placedV24 = orderPlacedV24Frame(24, 1);
    ByteBuffer continued = orderFillsContinuedFrame(24, 1);
    ByteBuffer moved = positionMovedFrame(22);
    ThreadMXBean bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    long threadId = Thread.currentThread().threadId();
    for (int iteration = 0; iteration < 1_000_000; iteration++) {
      OrderFilledDecoder.validate(filled, 0);
      OrdersCanceledDecoder.validate(canceled, 0);
      OrdersCanceledDecoder.validate(canceledV25, 0);
      OrderPlacedDecoder.validate(placed, 0);
      OrderPlacedDecoder.validate(placedV24, 0);
      OrderFillsContinuedDecoder.validate(continued, 0);
      PositionMovedDecoder.validate(moved, 0);
      sink += OrderFilledDecoder.matchId(filled, 0, 0);
      sink += OrdersCanceledDecoder.orderId(canceled, 0, 0);
      sink += OrdersCanceledDecoder.cancelCorrelationId(canceledV25, 0);
      sink += OrderPlacedDecoder.orderId(placed, 0);
      sink += OrderPlacedDecoder.isLastMessage(placedV24, 0) ? 1 : 0;
      sink += OrderFillsContinuedDecoder.fillMatchId(continued, 0, 0);
      sink += PositionMovedDecoder.matchId(moved, 0);
    }
    long before = bean.getThreadAllocatedBytes(threadId);
    for (int iteration = 0; iteration < 100_000; iteration++) {
      OrderFilledDecoder.validate(filled, 0);
      OrdersCanceledDecoder.validate(canceled, 0);
      OrdersCanceledDecoder.validate(canceledV25, 0);
      OrderPlacedDecoder.validate(placed, 0);
      OrderPlacedDecoder.validate(placedV24, 0);
      OrderFillsContinuedDecoder.validate(continued, 0);
      PositionMovedDecoder.validate(moved, 0);
      sink += OrderFilledDecoder.matchId(filled, 0, 0);
      sink += OrdersCanceledDecoder.orderId(canceled, 0, 0);
      sink += OrdersCanceledDecoder.cancelCorrelationId(canceledV25, 0);
      sink += OrderPlacedDecoder.orderId(placed, 0);
      sink += OrderPlacedDecoder.isLastMessage(placedV24, 0) ? 1 : 0;
      sink += OrderFillsContinuedDecoder.fillMatchId(continued, 0, 0);
      sink += PositionMovedDecoder.matchId(moved, 0);
    }
    assertEquals(0L, bean.getThreadAllocatedBytes(threadId) - before);
  }

  private static ByteBuffer orderFilledFrame() {
    ByteBuffer frame = ByteBuffer.allocateDirect(160).order(ByteOrder.LITTLE_ENDIAN);
    TcpHeaderCodec.encode(frame, 0, 0, 116, 300, 11, 20L, 19L, 100L);
    frame.putLong(32, 1001L);
    frame.putLong(40, 1002L);
    frame.putShort(48, (short) 60);
    frame.putShort(50, (short) 1);
    int fill = 52;
    frame.putLong(fill, 2001L);
    frame.putLong(fill + 8, 2002L);
    frame.putLong(fill + 16, 2003L);
    frame.putLong(fill + 24, 2004L);
    frame.putLong(fill + 32, 199_000_000L);
    Decimal72Codec.put(frame, fill + 40, 3L, -2);
    Decimal72Codec.put(frame, fill + 49, 7L, -2);
    frame.put(fill + 58, (byte) -1);
    frame.put(fill + 59, (byte) 3);
    frame.putShort(112, (short) 34);
    frame.putShort(114, (short) 0);
    TcpHeaderCodec.zeroPadding(frame, 0, 116);
    return frame;
  }

  private static ByteBuffer canceledFrame() {
    ByteBuffer frame = ByteBuffer.allocateDirect(128).order(ByteOrder.LITTLE_ENDIAN);
    TcpHeaderCodec.encode(frame, 0, 0, 88, 310, 11, 21L, 20L, 101L);
    frame.putLong(32, 3001L);
    frame.putLong(40, 3002L);
    frame.put(48, (byte) 1);
    frame.putShort(49, (short) 35);
    frame.putShort(51, (short) 1);
    int order = 53;
    frame.putLong(order, 4001L);
    frame.putLong(order + 8, 4002L);
    frame.putLong(order + 16, 4003L);
    Decimal72Codec.put(frame, order + 24, 5L, -2);
    frame.put(order + 33, (byte) 17);
    frame.put(order + 34, (byte) 1);
    return frame;
  }

  private static ByteBuffer orderPlacedFrame() {
    ByteBuffer frame = ByteBuffer.allocateDirect(160).order(ByteOrder.LITTLE_ENDIAN);
    TcpHeaderCodec.encode(frame, 0, 0, 128, 312, 11, 22L, 21L, 102L);
    int body = 32;
    frame.putLong(body, 5001L);
    frame.putLong(body + 8, 5002L);
    frame.putLong(body + 16, 5003L);
    frame.putLong(body + 24, 5004L);
    frame.putLong(body + 32, 5005L);
    frame.putLong(body + 40, 210_000_000L);
    Decimal72Codec.put(frame, body + 48, 10L, -2);
    Decimal72Codec.put(frame, body + 57, 2L, -2);
    Decimal72Codec.put(frame, body + 66, 8L, -2);
    frame.put(body + 75, (byte) 1);
    frame.put(body + 76, (byte) 0);
    frame.put(body + 77, (byte) 0);
    frame.put(body + 78, (byte) 0);
    frame.put(body + 79, (byte) 0);
    frame.putLong(body + 80, 5006L);
    frame.putShort(body + 88, (short) 25);
    frame.putShort(body + 90, (short) 0);
    frame.putShort(body + 92, (short) 34);
    frame.putShort(body + 94, (short) 0);
    return frame;
  }

  private static ByteBuffer positionMovedFrame(int version) {
    ByteBuffer frame = ByteBuffer.allocateDirect(88).order(ByteOrder.LITTLE_ENDIAN);
    TcpHeaderCodec.encode(frame, 0, 0, 84, 330, version, 23L, 22L, 103L);
    int body = 32;
    frame.putLong(body, 6001L);
    frame.putLong(body + 8, 6002L);
    frame.putLong(body + 16, 6003L);
    frame.putLong(body + 24, 6004L);
    frame.putLong(body + 32, 42_500_000_000_000L);
    Decimal72Codec.put(frame, body + 40, 15L, -2);
    frame.put(body + 49, (byte) -1);
    frame.put(body + 50, (byte) 1);
    frame.put(body + 51, (byte) 1);
    TcpHeaderCodec.zeroPadding(frame, 0, 84);
    return frame;
  }

  private static ByteBuffer canceledV25Frame(long cancelCorrelationId, int cancelApiKeyId) {
    ByteBuffer frame = ByteBuffer.allocateDirect(128).order(ByteOrder.LITTLE_ENDIAN);
    TcpHeaderCodec.encode(frame, 0, 0, 100, 310, 25, 21L, 20L, 101L);
    int body = 32;
    frame.putLong(body, 3001L);
    frame.putLong(body + 8, 3002L);
    frame.put(body + 16, (byte) 1);
    frame.putLong(body + 17, cancelCorrelationId);
    frame.putInt(body + 25, cancelApiKeyId);
    int orders = body + 29;
    frame.putShort(orders, (short) 35);
    frame.putShort(orders + 2, (short) 1);
    int order = orders + 4;
    frame.putLong(order, 4001L);
    frame.putLong(order + 8, 4002L);
    frame.putLong(order + 16, 4003L);
    Decimal72Codec.put(frame, order + 24, 5L, -2);
    frame.put(order + 33, (byte) 12);
    frame.put(order + 34, (byte) 0);
    TcpHeaderCodec.zeroPadding(frame, 0, 100);
    return frame;
  }

  private static ByteBuffer orderPlacedV24Frame(int version, int messageFlags) {
    ByteBuffer frame = ByteBuffer.allocateDirect(160).order(ByteOrder.LITTLE_ENDIAN);
    TcpHeaderCodec.encode(frame, 0, 0, 129, 312, version, 22L, 21L, 102L);
    int body = 32;
    frame.putLong(body, 5001L);
    frame.putLong(body + 8, 5002L);
    frame.putLong(body + 16, 5003L);
    frame.putLong(body + 24, 5004L);
    frame.putLong(body + 32, 5005L);
    frame.putLong(body + 40, 210_000_000L);
    Decimal72Codec.put(frame, body + 48, 10L, -2);
    Decimal72Codec.put(frame, body + 57, 2L, -2);
    Decimal72Codec.put(frame, body + 66, 8L, -2);
    frame.put(body + 75, (byte) 1);
    frame.put(body + 76, (byte) 0);
    frame.put(body + 77, (byte) 0);
    frame.put(body + 78, (byte) 0);
    frame.put(body + 79, (byte) 0);
    frame.putLong(body + 80, 5006L);
    frame.put(body + 88, (byte) messageFlags);
    frame.putShort(body + 89, (short) 25);
    frame.putShort(body + 91, (short) 0);
    frame.putShort(body + 93, (short) 34);
    frame.putShort(body + 95, (short) 0);
    TcpHeaderCodec.zeroPadding(frame, 0, 129);
    return frame;
  }

  private static ByteBuffer orderFillsContinuedFrame(int version, int messageFlags) {
    int messageLength = 32 + 49 + 4 + 25 + 4 + 34;
    ByteBuffer frame = ByteBuffer.allocateDirect(160).order(ByteOrder.LITTLE_ENDIAN);
    TcpHeaderCodec.encode(frame, 0, 0, messageLength, 316, version, 24L, 22L, 104L);
    int body = 32;
    frame.putLong(body, 7001L);
    frame.putLong(body + 8, 7002L);
    frame.putLong(body + 16, 7003L);
    frame.putLong(body + 24, 7004L);
    frame.putLong(body + 32, 7005L);
    frame.putLong(body + 40, 7006L);
    frame.put(body + 48, (byte) messageFlags);
    int fills = body + 49;
    frame.putShort(fills, (short) 25);
    frame.putShort(fills + 2, (short) 1);
    int fill = fills + 4;
    frame.putLong(fill, 8001L);
    frame.putLong(fill + 8, 199_000_000L);
    Decimal72Codec.put(frame, fill + 16, 4L, -2);
    int legs = fill + 25;
    frame.putShort(legs, (short) 34);
    frame.putShort(legs + 2, (short) 1);
    int leg = legs + 4;
    frame.putLong(leg, 9001L);
    frame.putLong(leg + 8, 9002L);
    frame.putLong(leg + 16, -10_000_000L);
    Decimal72Codec.put(frame, leg + 24, 8L, -3);
    frame.put(leg + 33, (byte) -1);
    TcpHeaderCodec.zeroPadding(frame, 0, messageLength);
    return frame;
  }
}
