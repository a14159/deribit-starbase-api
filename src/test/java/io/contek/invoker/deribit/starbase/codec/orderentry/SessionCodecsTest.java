package io.contek.invoker.deribit.starbase.codec.orderentry;

import static io.contek.invoker.deribit.starbase.testutil.TestAssertions.assertEquals;
import static io.contek.invoker.deribit.starbase.testutil.TestAssertions.assertFalse;
import static io.contek.invoker.deribit.starbase.testutil.TestAssertions.assertThrows;
import static io.contek.invoker.deribit.starbase.testutil.TestAssertions.assertTrue;

import com.sun.management.ThreadMXBean;
import io.contek.invoker.deribit.starbase.codec.common.TcpHeaderCodec;
import io.contek.invoker.deribit.starbase.common.StarbaseProtocolException;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public final class SessionCodecsTest {

  private static volatile long sink;

  public void testLogonEncoderAndDecoderPinCredentialsResetAndPadding() {
    ByteBuffer frame = ByteBuffer.allocateDirect(128).order(ByteOrder.LITTLE_ENDIAN);
    char[] client = "client-1".toCharArray();
    char[] secret = "secret-value".toCharArray();

    int encoded =
        LogonEncoder.encode(frame, 3, client, secret, true, 7L, 6L, 99L);

    assertEquals(104, encoded);
    assertEquals(1, TcpHeaderCodec.messageTypeId(frame, 3));
    assertEquals(101, TcpHeaderCodec.messageLength(frame, 3));
    assertEquals(25, TcpHeaderCodec.version(frame, 3));
    LogonDecoder.validate(frame, 3);
    assertEquals('c', LogonDecoder.clientIdByte(frame, 3, 0));
    assertEquals(0, LogonDecoder.clientIdByte(frame, 3, 8));
    assertEquals('s', LogonDecoder.secretByte(frame, 3, 0));
    assertEquals(1, LogonDecoder.resetSequenceNumber(frame, 3));
    assertEquals(25, LogonDecoder.schemaVersion(frame, 3));
    assertEquals(0, LogonDecoder.cancelOnDisconnect(frame, 3));
    assertTrue(LogonDecoder.hasLiquidationNotifications(frame, 3));
    assertEquals(0, LogonDecoder.liquidationNotifications(frame, 3));
    assertEquals(104, TcpHeaderCodec.validateFrame(frame, 3));
  }

  public void testLogonPinsExplicitSchemaNegotiationCancelOnDisconnectAndLiquidationOptIn() {
    ByteBuffer frame = ByteBuffer.allocateDirect(128).order(ByteOrder.LITTLE_ENDIAN);

    LogonEncoder.encode(
        frame, 0, "client".toCharArray(), "secret".toCharArray(), false,
        14, true, 1L, 0L, 2L);

    LogonDecoder.validate(frame, 0);
    assertEquals(14, LogonDecoder.schemaVersion(frame, 0));
    assertEquals(1, LogonDecoder.cancelOnDisconnect(frame, 0));
    assertEquals(0, LogonDecoder.liquidationNotifications(frame, 0));

    LogonEncoder.encode(
        frame, 0, "client".toCharArray(), "secret".toCharArray(), true,
        22, false, true, 2L, 0L, 3L);
    LogonDecoder.validate(frame, 0);
    assertEquals(22, LogonDecoder.schemaVersion(frame, 0));
    assertEquals(1, LogonDecoder.liquidationNotifications(frame, 0));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            LogonEncoder.encode(
                frame, 0, "client".toCharArray(), "secret".toCharArray(), true,
                21, false, true, 3L, 0L, 4L));

    ByteBuffer legacy = ByteBuffer.allocateDirect(128).order(ByteOrder.LITTLE_ENDIAN);
    TcpHeaderCodec.encode(legacy, 0, 0, 100, 1, 19, 1L, 0L, 2L);
    legacy.put(32, (byte) 'c');
    legacy.put(48, (byte) 's');
    legacy.put(96, (byte) 0);
    legacy.putShort(97, (short) 19);
    legacy.put(99, (byte) 0);
    TcpHeaderCodec.zeroPadding(legacy, 0, 100);
    LogonDecoder.validate(legacy, 0);
    assertFalse(LogonDecoder.hasLiquidationNotifications(legacy, 0));
    assertThrows(
        StarbaseProtocolException.class, () -> LogonDecoder.liquidationNotifications(legacy, 0));
  }

  public void testHeartbeatAndRecoveryMessagesRetainExactSequences() {
    ByteBuffer frame = ByteBuffer.allocateDirect(128).order(ByteOrder.LITTLE_ENDIAN);
    HeartbeatCodec.encode(frame, 0, 123L, 10L, 9L, 100L);
    HeartbeatCodec.validate(frame, 0);
    assertEquals(123L, HeartbeatCodec.correlationId(frame, 0));

    ResendRequestCodec.encode(frame, 0, 50L, 75L, 11L, 10L, 101L);
    ResendRequestCodec.validate(frame, 0);
    assertEquals(50L, ResendRequestCodec.fromSequenceNumber(frame, 0));
    assertEquals(75L, ResendRequestCodec.toSequenceNumber(frame, 0));

    GapFillDecoder.validate(frameFor(21, 40, 88L), 0);
    assertEquals(88L, GapFillDecoder.newSequenceNumber(frameFor(21, 40, 88L), 0));
  }

  public void testCorruptCredentialsRangesAndRejectReasonsFailClosed() {
    ByteBuffer frame = ByteBuffer.allocateDirect(128).order(ByteOrder.LITTLE_ENDIAN);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            LogonEncoder.encode(
                frame,
                0,
                "0123456789abcdefg".toCharArray(),
                "secret".toCharArray(),
                false,
                1L,
                0L,
                1L));
    ByteBuffer reject = frameFor(30, 42, 1L);
    reject.put(40, (byte) 0);
    reject.put(41, (byte) 0);
    assertThrows(StarbaseProtocolException.class, () -> SessionRejectDecoder.validate(reject, 0));
  }

  public void testConfirmationLogoutLoggedOutTestRequestGapFillAndRejectRoundTrip() {
    ByteBuffer frame = ByteBuffer.allocateDirect(512).order(ByteOrder.LITTLE_ENDIAN);

    assertEquals(
        40,
        LogonConfirmationCodec.encode(frame, 0, 30, 25, 1L, 0L, 10L));
    LogonConfirmationCodec.validate(frame, 0);
    assertEquals(30, LogonConfirmationCodec.heartbeatIntervalSeconds(frame, 0));
    assertEquals(25, LogonConfirmationCodec.schemaVersion(frame, 0));
    frame.putShort(TcpHeaderCodec.ENCODED_LENGTH + 4, (short) 26);
    assertThrows(StarbaseProtocolException.class, () -> LogonConfirmationCodec.validate(frame, 0));

    assertEquals(40, LogoutCodec.encode(frame, 0, "bye".toCharArray(), 2L, 1L, 11L));
    LogoutCodec.validate(frame, 0);
    assertEquals(3, LogoutCodec.reasonLength(frame, 0));
    assertEquals('e', LogoutCodec.reasonByte(frame, 0, 2));

    assertEquals(
        40, LoggedOutCodec.encode(frame, 0, new char[0], 3L, 2L, 12L));
    LoggedOutCodec.validate(frame, 0);
    assertEquals(0, LoggedOutCodec.reasonLength(frame, 0));
    assertFalse(LoggedOutCodec.isSequenceResetReason(frame, 0));

    TestRequestCodec.encode(frame, 0, 44L, 4L, 3L, 13L);
    TestRequestCodec.validate(frame, 0);
    assertEquals(44L, TestRequestCodec.correlationId(frame, 0));

    GapFillEncoder.encode(frame, 0, 90L, 5L, 4L, 14L);
    GapFillDecoder.validate(frame, 0);
    assertEquals(90L, GapFillDecoder.newSequenceNumber(frame, 0));

    assertEquals(
        48,
        SessionRejectEncoder.encode(
            frame, 0, 5L, 7, "bad".toCharArray(), 6L, 5L, 15L));
    SessionRejectDecoder.validate(frame, 0);
    assertEquals(5L, SessionRejectDecoder.refSequenceNumber(frame, 0));
    assertEquals(7, SessionRejectDecoder.reason(frame, 0));
    assertEquals(3, SessionRejectDecoder.detailsLength(frame, 0));
    assertEquals('b', SessionRejectDecoder.detailsByte(frame, 0, 0));
    frame.put(32 + 8, (byte) 8);
    assertThrows(StarbaseProtocolException.class, () -> SessionRejectDecoder.validate(frame, 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> SessionRejectEncoder.encode(frame, 0, 5L, 8, new char[0], 6L, 5L, 15L));
  }

  public void testWrongTemplateLengthPaddingAsciiBooleanAndTruncationFailClosed() {
    ByteBuffer frame = ByteBuffer.allocateDirect(128).order(ByteOrder.LITTLE_ENDIAN);
    LogonEncoder.encode(
        frame,
        0,
        "client".toCharArray(),
        "secret".toCharArray(),
        false,
        1L,
        0L,
        1L);

    frame.put(32 + 7, (byte) 'x');
    assertThrows(StarbaseProtocolException.class, () -> LogonDecoder.validate(frame, 0));
    frame.put(32 + 7, (byte) 0);
    frame.put(32 + 64, (byte) 2);
    assertThrows(StarbaseProtocolException.class, () -> LogonDecoder.validate(frame, 0));
    frame.put(32 + 64, (byte) 0);
    frame.putShort(32 + 65, (short) 13);
    assertThrows(StarbaseProtocolException.class, () -> LogonDecoder.validate(frame, 0));
    frame.putShort(32 + 65, (short) 16);
    frame.put(32 + 67, (byte) 2);
    assertThrows(StarbaseProtocolException.class, () -> LogonDecoder.validate(frame, 0));
    frame.put(32 + 67, (byte) 0);
    frame.put(32 + 68, (byte) 2);
    assertThrows(StarbaseProtocolException.class, () -> LogonDecoder.validate(frame, 0));
    frame.put(32 + 68, (byte) 1);
    frame.putShort(32 + 65, (short) 21);
    assertThrows(StarbaseProtocolException.class, () -> LogonDecoder.validate(frame, 0));
    frame.putShort(32 + 65, (short) 23);
    frame.put(32 + 68, (byte) 0);
    frame.putShort(4, (short) 2);
    assertThrows(StarbaseProtocolException.class, () -> LogonDecoder.validate(frame, 0));
    frame.putShort(4, (short) 1);
    frame.put(101, (byte) 1);
    assertThrows(StarbaseProtocolException.class, () -> LogonDecoder.validate(frame, 0));
    frame.put(101, (byte) 0);
    frame.limit(103);
    assertThrows(StarbaseProtocolException.class, () -> LogonDecoder.validate(frame, 0));
  }

  public void testLoggedOutIdentifiesExactSequenceResetReasonWithoutAllocation() {
    ByteBuffer frame = ByteBuffer.allocateDirect(128).order(ByteOrder.LITTLE_ENDIAN);
    LoggedOutCodec.encode(frame, 4, "SEQUENCE_RESET".toCharArray(), 3L, 2L, 12L);
    LoggedOutCodec.validate(frame, 4);
    assertTrue(LoggedOutCodec.isSequenceResetReason(frame, 4));

    String[] nonResets = {
      "",
      "sequence_reset",
      "SEQUENCE_RESET2",
      "SEQUENCE_RESE",
      "sequence number too low",
      "maintenance"
    };
    for (String reason : nonResets) {
      ByteBuffer other = ByteBuffer.allocateDirect(128).order(ByteOrder.LITTLE_ENDIAN);
      LoggedOutCodec.encode(other, 0, reason.toCharArray(), 3L, 2L, 12L);
      LoggedOutCodec.validate(other, 0);
      assertFalse(LoggedOutCodec.isSequenceResetReason(other, 0), "unexpected match for " + reason);
    }

    ThreadMXBean bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    if (!bean.isThreadAllocatedMemorySupported()) {
      return;
    }
    bean.setThreadAllocatedMemoryEnabled(true);
    for (int iteration = 0; iteration < 500_000; iteration++) {
      sink += LoggedOutCodec.isSequenceResetReason(frame, 4) ? 1 : 0;
    }
    long threadId = Thread.currentThread().threadId();
    long before = bean.getThreadAllocatedBytes(threadId);
    for (int iteration = 0; iteration < 100_000; iteration++) {
      sink += LoggedOutCodec.isSequenceResetReason(frame, 4) ? 1 : 0;
    }
    assertEquals(0L, bean.getThreadAllocatedBytes(threadId) - before);
  }

  public void testValidSessionDecodeAllocatesNothingAfterWarmup() {
    ByteBuffer logon = ByteBuffer.allocateDirect(128).order(ByteOrder.LITTLE_ENDIAN);
    LogonEncoder.encode(
        logon,
        0,
        "client".toCharArray(),
        "secret".toCharArray(),
        false,
        1L,
        0L,
        1L);
    ByteBuffer heartbeat = ByteBuffer.allocateDirect(64).order(ByteOrder.LITTLE_ENDIAN);
    HeartbeatCodec.encode(heartbeat, 0, 1L, 2L, 1L, 2L);
    ThreadMXBean bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    long threadId = Thread.currentThread().threadId();
    for (int iteration = 0; iteration < 1_000_000; iteration++) {
      LogonDecoder.validate(logon, 0);
      HeartbeatCodec.validate(heartbeat, 0);
      sink += LogonDecoder.clientIdByte(logon, 0, 0);
      sink += HeartbeatCodec.correlationId(heartbeat, 0);
    }
    long before = bean.getThreadAllocatedBytes(threadId);
    for (int iteration = 0; iteration < 100_000; iteration++) {
      LogonDecoder.validate(logon, 0);
      HeartbeatCodec.validate(heartbeat, 0);
      sink += LogonDecoder.clientIdByte(logon, 0, 0);
      sink += HeartbeatCodec.correlationId(heartbeat, 0);
    }
    long allocated = bean.getThreadAllocatedBytes(threadId) - before;

    assertEquals(0L, allocated);
  }

  private static ByteBuffer frameFor(int templateId, int length, long firstBodyLong) {
    ByteBuffer frame = ByteBuffer.allocateDirect(64).order(ByteOrder.LITTLE_ENDIAN);
    TcpHeaderCodec.encode(frame, 0, 0, length, templateId, 11, 1L, 0L, 1L);
    frame.putLong(32, firstBodyLong);
    TcpHeaderCodec.zeroPadding(frame, 0, length);
    return frame;
  }
}
