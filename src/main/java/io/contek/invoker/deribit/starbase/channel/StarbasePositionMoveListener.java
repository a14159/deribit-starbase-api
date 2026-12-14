package io.contek.invoker.deribit.starbase.channel;

/**
 * Allocation-free callback containing one opt-in {@code PositionMoved} (template 330) liquidation
 * position assignment (LSP or ADL), deduplicated across paired A/B order-entry sessions by exact
 * {@code matchId}.
 */
@FunctionalInterface
public interface StarbasePositionMoveListener {

  /**
   * @param side {@code 1} (BUY) or {@code -1} (SELL) for this portfolio's position change
   * @param role {@code 1} (TAKER, liquidated portfolio) or {@code 2} (MAKER, receiving portfolio)
   * @param reason {@code 1} (LSP) or {@code 2} (ADL)
   */
  void onPositionMove(
      long timestampNanos,
      long execId,
      long instrumentId,
      long matchId,
      long priceMantissa,
      long quantityMantissa,
      int quantityExponent,
      int side,
      int role,
      int reason);
}
