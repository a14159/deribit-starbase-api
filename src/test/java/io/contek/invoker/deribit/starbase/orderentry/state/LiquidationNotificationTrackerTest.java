package io.contek.invoker.deribit.starbase.orderentry.state;

import static io.contek.invoker.deribit.starbase.testutil.TestAssertions.assertEquals;
import static io.contek.invoker.deribit.starbase.testutil.TestAssertions.assertThrows;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;

public final class LiquidationNotificationTrackerTest {

  private static volatile int sink;

  public void testPositionMovesDeduplicateByExactMatchIdAndFailClosedOnContradiction() {
    LiquidationNotificationTracker tracker = new LiquidationNotificationTracker(4);

    assertEquals(
        LiquidationNotificationTracker.RESULT_NEW,
        tracker.recordPositionMove(1001L, 2001L, 501L, 0L, 40_000_000_000L, 10L, -2, -1, 1, 1));
    assertEquals(
        LiquidationNotificationTracker.RESULT_DUPLICATE,
        tracker.recordPositionMove(1001L, 2001L, 501L, 0L, 40_000_000_000L, 10L, -2, -1, 1, 1));
    assertEquals(1, tracker.positionMoveCount());

    assertEquals(
        LiquidationNotificationTracker.RESULT_CONFLICT,
        tracker.recordPositionMove(1002L, 2001L, 501L, 0L, 40_000_000_000L, 10L, -2, -1, 1, 1));
    assertEquals(
        LiquidationNotificationTracker.RESULT_CONFLICT,
        tracker.recordPositionMove(1001L, 2002L, 501L, 0L, 40_000_000_000L, 10L, -2, -1, 1, 1));
    assertEquals(
        LiquidationNotificationTracker.RESULT_CONFLICT,
        tracker.recordPositionMove(1001L, 2001L, 502L, 0L, 40_000_000_000L, 10L, -2, -1, 1, 1));
    assertEquals(
        LiquidationNotificationTracker.RESULT_CONFLICT,
        tracker.recordPositionMove(1001L, 2001L, 501L, 0L, 41_000_000_000L, 10L, -2, -1, 1, 1));
    assertEquals(
        LiquidationNotificationTracker.RESULT_CONFLICT,
        tracker.recordPositionMove(1001L, 2001L, 501L, 0L, 40_000_000_000L, 11L, -2, -1, 1, 1));
    assertEquals(
        LiquidationNotificationTracker.RESULT_CONFLICT,
        tracker.recordPositionMove(1001L, 2001L, 501L, 0L, 40_000_000_000L, 10L, -3, -1, 1, 1));
    assertEquals(
        LiquidationNotificationTracker.RESULT_CONFLICT,
        tracker.recordPositionMove(1001L, 2001L, 501L, 0L, 40_000_000_000L, 10L, -2, 1, 1, 1));
    assertEquals(
        LiquidationNotificationTracker.RESULT_CONFLICT,
        tracker.recordPositionMove(1001L, 2001L, 501L, 0L, 40_000_000_000L, 10L, -2, -1, 2, 1));
    assertEquals(
        LiquidationNotificationTracker.RESULT_CONFLICT,
        tracker.recordPositionMove(1001L, 2001L, 501L, 0L, 40_000_000_000L, 10L, -2, -1, 1, 2));

    assertEquals(
        LiquidationNotificationTracker.RESULT_NEW,
        tracker.recordPositionMove(
            1002L, 2002L, 501L, Long.MIN_VALUE + 1, 40_000_000_000L, 5L, -2, 1, 2, 2));
    assertEquals(
        LiquidationNotificationTracker.RESULT_NEW,
        tracker.recordPositionMove(
            1003L, 2003L, 501L, Long.MAX_VALUE, 40_000_000_000L, 5L, -2, 1, 2, 2));
    assertEquals(
        LiquidationNotificationTracker.RESULT_NEW,
        tracker.recordPositionMove(
            1004L, 2004L, 501L, -1L, 40_000_000_000L, 5L, -2, 1, 2, 2));
    assertEquals(4, tracker.positionMoveCount());
    assertThrows(
        IllegalStateException.class,
        () ->
            tracker.recordPositionMove(
                1005L, 2005L, 501L, 99L, 40_000_000_000L, 5L, -2, 1, 2, 2));
  }

  public void testLiquidationFillsDeduplicateByExactMatchIdAndFailClosedOnContradiction() {
    LiquidationNotificationTracker tracker = new LiquidationNotificationTracker(2);

    assertEquals(
        LiquidationNotificationTracker.RESULT_NEW,
        tracker.recordLiquidationFill(
            3001L, 4001L, 777L, 888L, 501L, 9001L, 25_000_000_000L, 5L, -2, 5L, -2, -1, 6));
    assertEquals(
        LiquidationNotificationTracker.RESULT_DUPLICATE,
        tracker.recordLiquidationFill(
            3001L, 4001L, 777L, 888L, 501L, 9001L, 25_000_000_000L, 5L, -2, 5L, -2, -1, 6));
    assertEquals(1, tracker.liquidationFillCount());

    assertEquals(
        LiquidationNotificationTracker.RESULT_CONFLICT,
        tracker.recordLiquidationFill(
            3001L, 4001L, 777L, 889L, 501L, 9001L, 25_000_000_000L, 5L, -2, 5L, -2, -1, 6));
    assertEquals(
        LiquidationNotificationTracker.RESULT_CONFLICT,
        tracker.recordLiquidationFill(
            3001L, 4001L, 777L, 888L, 501L, 9001L, 25_000_000_000L, 6L, -2, 5L, -2, -1, 6));
    assertEquals(
        LiquidationNotificationTracker.RESULT_CONFLICT,
        tracker.recordLiquidationFill(
            3001L, 4001L, 777L, 888L, 501L, 9001L, 25_000_000_000L, 5L, -2, 5L, -2, -1, 4));

    assertEquals(
        LiquidationNotificationTracker.RESULT_NEW,
        tracker.recordLiquidationFill(
            3002L, 4002L, 778L, 889L, 501L, 9002L, 25_000_000_000L, 5L, -2, 5L, -2, 1, 4));
    assertThrows(
        IllegalStateException.class,
        () ->
            tracker.recordLiquidationFill(
                3003L, 4003L, 779L, 890L, 501L, 9003L, 25_000_000_000L, 5L, -2, 5L, -2, 1, 4));
  }

  public void testInvalidCapacityFailsAtConstruction() {
    assertThrows(IllegalArgumentException.class, () -> new LiquidationNotificationTracker(0));
    assertThrows(IllegalArgumentException.class, () -> new LiquidationNotificationTracker(-1));
  }

  public void testWarmedTrackerAllocatesNothing() {
    ThreadMXBean bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    if (!bean.isThreadAllocatedMemorySupported()) {
      return;
    }
    bean.setThreadAllocatedMemoryEnabled(true);
    LiquidationNotificationTracker tracker = new LiquidationNotificationTracker(16);
    for (int iteration = 0; iteration < 200_000; iteration++) {
      exercise(tracker, iteration + 1L);
    }
    long threadId = Thread.currentThread().threadId();
    long before = bean.getThreadAllocatedBytes(threadId);
    for (int iteration = 0; iteration < 50_000; iteration++) {
      exercise(tracker, 500_000L + iteration);
    }
    assertEquals(
        0L,
        bean.getThreadAllocatedBytes(threadId) - before,
        "liquidation notification tracker allocated bytes");
  }

  private static void exercise(LiquidationNotificationTracker tracker, long matchId) {
    sink +=
        tracker.recordPositionMove(1001L, 2001L, 501L, matchId, 40_000_000_000L, 10L, -2, -1, 1, 1);
    sink +=
        tracker.recordPositionMove(1001L, 2001L, 501L, matchId, 40_000_000_000L, 10L, -2, -1, 1, 1);
    sink +=
        tracker.recordLiquidationFill(
            3001L, 4001L, 777L, 888L, 501L, matchId, 25_000_000_000L, 5L, -2, 5L, -2, -1, 6);
    sink +=
        tracker.recordLiquidationFill(
            3001L, 4001L, 777L, 888L, 501L, matchId, 25_000_000_000L, 5L, -2, 5L, -2, -1, 6);
    tracker.clear();
  }
}
