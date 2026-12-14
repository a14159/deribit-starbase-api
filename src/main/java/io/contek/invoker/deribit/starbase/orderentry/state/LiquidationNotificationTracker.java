package io.contek.invoker.deribit.starbase.orderentry.state;

import java.util.Arrays;

/**
 * Bounded O(1) primitive deduplicator for opt-in portfolio-wide liquidation notifications
 * ({@code PositionMoved} 330 and liquidation {@code OrderFilled} 300 fills) delivered on both A and
 * B order-entry sessions. Contradictory duplicates for the same {@code matchId} are reported as
 * conflicts so the caller can fail closed; capacity exhaustion throws {@link IllegalStateException}.
 */
public final class LiquidationNotificationTracker {

  public static final int RESULT_NEW = 1;
  public static final int RESULT_DUPLICATE = 2;
  public static final int RESULT_CONFLICT = 3;

  private static final int MAXIMUM_CAPACITY = 1 << 29;

  private final int capacity;
  private final int mask;

  // PositionMoved open-addressed primitive hash table keyed by matchId.
  private final byte[] pmOccupied;
  private final long[] pmMatchIds;
  private final long[] pmTimestamps;
  private final long[] pmExecIds;
  private final long[] pmInstrumentIds;
  private final long[] pmPrices;
  private final long[] pmQuantities;
  private final byte[] pmQuantityExponents;
  private final byte[] pmSides;
  private final byte[] pmRoles;
  private final byte[] pmReasons;
  private int pmSize;

  // Liquidation OrderFilled open-addressed primitive hash table keyed by matchId.
  private final byte[] lfOccupied;
  private final long[] lfMatchIds;
  private final long[] lfTimestamps;
  private final long[] lfExecIds;
  private final long[] lfClientOrderIds;
  private final long[] lfOrderIds;
  private final long[] lfInstrumentIds;
  private final long[] lfPrices;
  private final long[] lfFillQuantities;
  private final byte[] lfFillExponents;
  private final long[] lfTotalFilleds;
  private final byte[] lfTotalExponents;
  private final byte[] lfSides;
  private final byte[] lfFlags;
  private int lfSize;

  public LiquidationNotificationTracker(int capacity) {
    if (capacity < 1 || capacity > MAXIMUM_CAPACITY) {
      throw new IllegalArgumentException(
          "capacity must be in [1, " + MAXIMUM_CAPACITY + "]: " + capacity);
    }
    this.capacity = capacity;
    int tableSize = Integer.highestOneBit(capacity * 2 - 1) << 1;
    this.mask = tableSize - 1;

    pmOccupied = new byte[tableSize];
    pmMatchIds = new long[tableSize];
    pmTimestamps = new long[tableSize];
    pmExecIds = new long[tableSize];
    pmInstrumentIds = new long[tableSize];
    pmPrices = new long[tableSize];
    pmQuantities = new long[tableSize];
    pmQuantityExponents = new byte[tableSize];
    pmSides = new byte[tableSize];
    pmRoles = new byte[tableSize];
    pmReasons = new byte[tableSize];

    lfOccupied = new byte[tableSize];
    lfMatchIds = new long[tableSize];
    lfTimestamps = new long[tableSize];
    lfExecIds = new long[tableSize];
    lfClientOrderIds = new long[tableSize];
    lfOrderIds = new long[tableSize];
    lfInstrumentIds = new long[tableSize];
    lfPrices = new long[tableSize];
    lfFillQuantities = new long[tableSize];
    lfFillExponents = new byte[tableSize];
    lfTotalFilleds = new long[tableSize];
    lfTotalExponents = new byte[tableSize];
    lfSides = new byte[tableSize];
    lfFlags = new byte[tableSize];
  }

  public synchronized int recordPositionMove(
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
    int slot = mix64(matchId) & mask;
    while (pmOccupied[slot] != 0) {
      if (pmMatchIds[slot] == matchId) {
        if (pmTimestamps[slot] == timestampNanos
            && pmExecIds[slot] == execId
            && pmInstrumentIds[slot] == instrumentId
            && pmPrices[slot] == priceMantissa
            && pmQuantities[slot] == quantityMantissa
            && pmQuantityExponents[slot] == (byte) quantityExponent
            && pmSides[slot] == (byte) side
            && pmRoles[slot] == (byte) role
            && pmReasons[slot] == (byte) reason) {
          return RESULT_DUPLICATE;
        }
        return RESULT_CONFLICT;
      }
      slot = (slot + 1) & mask;
    }
    if (pmSize >= capacity) {
      throw new IllegalStateException("position-move match-ID capacity exhausted");
    }
    pmOccupied[slot] = 1;
    pmMatchIds[slot] = matchId;
    pmTimestamps[slot] = timestampNanos;
    pmExecIds[slot] = execId;
    pmInstrumentIds[slot] = instrumentId;
    pmPrices[slot] = priceMantissa;
    pmQuantities[slot] = quantityMantissa;
    pmQuantityExponents[slot] = (byte) quantityExponent;
    pmSides[slot] = (byte) side;
    pmRoles[slot] = (byte) role;
    pmReasons[slot] = (byte) reason;
    pmSize++;
    return RESULT_NEW;
  }

  public synchronized int recordLiquidationFill(
      long timestampNanos,
      long execId,
      long clientOrderId,
      long orderId,
      long instrumentId,
      long matchId,
      long priceMantissa,
      long fillQuantityMantissa,
      int fillQuantityExponent,
      long totalFilledMantissa,
      int totalFilledExponent,
      int side,
      int flags) {
    int slot = mix64(matchId) & mask;
    while (lfOccupied[slot] != 0) {
      if (lfMatchIds[slot] == matchId) {
        if (lfTimestamps[slot] == timestampNanos
            && lfExecIds[slot] == execId
            && lfClientOrderIds[slot] == clientOrderId
            && lfOrderIds[slot] == orderId
            && lfInstrumentIds[slot] == instrumentId
            && lfPrices[slot] == priceMantissa
            && lfFillQuantities[slot] == fillQuantityMantissa
            && lfFillExponents[slot] == (byte) fillQuantityExponent
            && lfTotalFilleds[slot] == totalFilledMantissa
            && lfTotalExponents[slot] == (byte) totalFilledExponent
            && lfSides[slot] == (byte) side
            && Byte.toUnsignedInt(lfFlags[slot]) == flags) {
          return RESULT_DUPLICATE;
        }
        return RESULT_CONFLICT;
      }
      slot = (slot + 1) & mask;
    }
    if (lfSize >= capacity) {
      throw new IllegalStateException("liquidation-fill match-ID capacity exhausted");
    }
    lfOccupied[slot] = 1;
    lfMatchIds[slot] = matchId;
    lfTimestamps[slot] = timestampNanos;
    lfExecIds[slot] = execId;
    lfClientOrderIds[slot] = clientOrderId;
    lfOrderIds[slot] = orderId;
    lfInstrumentIds[slot] = instrumentId;
    lfPrices[slot] = priceMantissa;
    lfFillQuantities[slot] = fillQuantityMantissa;
    lfFillExponents[slot] = (byte) fillQuantityExponent;
    lfTotalFilleds[slot] = totalFilledMantissa;
    lfTotalExponents[slot] = (byte) totalFilledExponent;
    lfSides[slot] = (byte) side;
    lfFlags[slot] = (byte) flags;
    lfSize++;
    return RESULT_NEW;
  }

  public synchronized int positionMoveCount() {
    return pmSize;
  }

  public synchronized int liquidationFillCount() {
    return lfSize;
  }

  public synchronized void clear() {
    Arrays.fill(pmOccupied, (byte) 0);
    Arrays.fill(lfOccupied, (byte) 0);
    pmSize = 0;
    lfSize = 0;
  }

  private static int mix64(long value) {
    long z = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
    z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
    return (int) (z ^ (z >>> 31));
  }
}
