package io.contek.invoker.deribit.starbase.channel;

/**
 * Allocation-free callback containing one opt-in exchange-initiated liquidation fill from
 * {@code OrderFilled} (template 300, {@code FillFlags.isLiquidation}), deduplicated across paired
 * A/B order-entry sessions by exact {@code matchId}.
 */
@FunctionalInterface
public interface StarbaseLiquidationFillListener {

  void onLiquidationFill(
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
      int flags);
}
