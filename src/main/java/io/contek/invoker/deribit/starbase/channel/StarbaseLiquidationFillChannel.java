package io.contek.invoker.deribit.starbase.channel;

import java.util.Arrays;
import java.util.Objects;

/** Stable liquidation-fill channel with allocation-free dispatch after registration. */
public final class StarbaseLiquidationFillChannel {

  private static final StarbaseLiquidationFillListener[] EMPTY =
      new StarbaseLiquidationFillListener[0];
  private volatile StarbaseLiquidationFillListener[] listeners = EMPTY;

  public synchronized StarbaseSubscription addListener(StarbaseLiquidationFillListener listener) {
    Objects.requireNonNull(listener, "listener");
    StarbaseLiquidationFillListener[] current = listeners;
    StarbaseLiquidationFillListener[] updated = Arrays.copyOf(current, current.length + 1);
    updated[current.length] = listener;
    listeners = updated;
    return new Registration(this, listener);
  }

  public void publish(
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
    StarbaseLiquidationFillListener[] snapshot = listeners;
    for (int index = 0; index < snapshot.length; index++) {
      snapshot[index].onLiquidationFill(
          timestampNanos,
          execId,
          clientOrderId,
          orderId,
          instrumentId,
          matchId,
          priceMantissa,
          fillQuantityMantissa,
          fillQuantityExponent,
          totalFilledMantissa,
          totalFilledExponent,
          side,
          flags);
    }
  }

  public int listenerCount() {
    return listeners.length;
  }

  private synchronized void remove(StarbaseLiquidationFillListener listener) {
    StarbaseLiquidationFillListener[] current = listeners;
    for (int index = 0; index < current.length; index++) {
      if (current[index] == listener) {
        StarbaseLiquidationFillListener[] updated =
            new StarbaseLiquidationFillListener[current.length - 1];
        System.arraycopy(current, 0, updated, 0, index);
        System.arraycopy(current, index + 1, updated, index, current.length - index - 1);
        listeners = updated;
        return;
      }
    }
  }

  private static final class Registration implements StarbaseSubscription {
    private StarbaseLiquidationFillChannel channel;
    private final StarbaseLiquidationFillListener listener;

    private Registration(
        StarbaseLiquidationFillChannel channel, StarbaseLiquidationFillListener listener) {
      this.channel = channel;
      this.listener = listener;
    }

    @Override
    public synchronized void close() {
      if (channel != null) {
        channel.remove(listener);
        channel = null;
      }
    }
  }
}
