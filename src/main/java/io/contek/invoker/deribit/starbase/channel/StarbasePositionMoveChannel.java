package io.contek.invoker.deribit.starbase.channel;

import java.util.Arrays;
import java.util.Objects;

/** Stable liquidation position-move channel with allocation-free dispatch after registration. */
public final class StarbasePositionMoveChannel {

  private static final StarbasePositionMoveListener[] EMPTY = new StarbasePositionMoveListener[0];
  private volatile StarbasePositionMoveListener[] listeners = EMPTY;

  public synchronized StarbaseSubscription addListener(StarbasePositionMoveListener listener) {
    Objects.requireNonNull(listener, "listener");
    StarbasePositionMoveListener[] current = listeners;
    StarbasePositionMoveListener[] updated = Arrays.copyOf(current, current.length + 1);
    updated[current.length] = listener;
    listeners = updated;
    return new Registration(this, listener);
  }

  public void publish(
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
    StarbasePositionMoveListener[] snapshot = listeners;
    for (int index = 0; index < snapshot.length; index++) {
      snapshot[index].onPositionMove(
          timestampNanos,
          execId,
          instrumentId,
          matchId,
          priceMantissa,
          quantityMantissa,
          quantityExponent,
          side,
          role,
          reason);
    }
  }

  public int listenerCount() {
    return listeners.length;
  }

  private synchronized void remove(StarbasePositionMoveListener listener) {
    StarbasePositionMoveListener[] current = listeners;
    for (int index = 0; index < current.length; index++) {
      if (current[index] == listener) {
        StarbasePositionMoveListener[] updated =
            new StarbasePositionMoveListener[current.length - 1];
        System.arraycopy(current, 0, updated, 0, index);
        System.arraycopy(current, index + 1, updated, index, current.length - index - 1);
        listeners = updated;
        return;
      }
    }
  }

  private static final class Registration implements StarbaseSubscription {
    private StarbasePositionMoveChannel channel;
    private final StarbasePositionMoveListener listener;

    private Registration(
        StarbasePositionMoveChannel channel, StarbasePositionMoveListener listener) {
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
