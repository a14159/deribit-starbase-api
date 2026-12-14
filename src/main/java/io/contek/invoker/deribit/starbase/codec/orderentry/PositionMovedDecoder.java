package io.contek.invoker.deribit.starbase.codec.orderentry;

import io.contek.invoker.deribit.starbase.codec.common.Decimal72Codec;
import io.contek.invoker.deribit.starbase.codec.common.OrderEntryTemplateDispatch;
import io.contek.invoker.deribit.starbase.codec.common.Price9Codec;
import io.contek.invoker.deribit.starbase.codec.common.TcpHeaderCodec;
import io.contek.invoker.deribit.starbase.codec.common.WirePrimitives;
import io.contek.invoker.deribit.starbase.common.StarbaseProtocolException;
import java.nio.ByteBuffer;

/** Hardcoded decoder for order-entry schema-v22+ PositionMoved (template 330). */
public final class PositionMovedDecoder {

  public static final int TEMPLATE_ID = 330;
  public static final int BLOCK_LENGTH = 52;
  public static final int MESSAGE_LENGTH = SessionCodecSupport.BODY_OFFSET + BLOCK_LENGTH;
  public static final int SINCE_VERSION = 22;
  public static final int SIDE_BUY = 1;
  public static final int SIDE_SELL = -1;
  public static final int ROLE_TAKER = 1;
  public static final int ROLE_MAKER = 2;
  public static final int REASON_LSP = 1;
  public static final int REASON_ADL = 2;

  public static void validate(ByteBuffer buffer, int offset) {
    OrderEntryTemplateDispatch.validateFrame(buffer, offset);
    requireTemplate(buffer, offset);
    if (TcpHeaderCodec.messageLength(buffer, offset) != MESSAGE_LENGTH) {
      throw new StarbaseProtocolException("unexpected PositionMoved messageLength");
    }
    int body = body(offset);
    WirePrimitives.requireBounds(buffer, body, BLOCK_LENGTH);
    requireRequiredLong(buffer.getLong(body), "timestamp");
    requireRequiredLong(buffer.getLong(body + 8), "execId");
    requireRequiredLong(buffer.getLong(body + 16), "instrumentId");
    requireRequiredLong(buffer.getLong(body + 24), "matchId");
    if (Price9Codec.isNull(buffer, body + 32)) {
      throw new StarbaseProtocolException("null PositionMoved price");
    }
    requirePositiveDecimal(buffer, body + 40, "quantity");
    int side = buffer.get(body + 49);
    if (side != SIDE_BUY && side != SIDE_SELL) {
      throw new StarbaseProtocolException("invalid PositionMoved side: " + side);
    }
    int role = buffer.get(body + 50);
    if (role != ROLE_TAKER && role != ROLE_MAKER) {
      throw new StarbaseProtocolException("invalid PositionMoved role: " + role);
    }
    int reason = buffer.get(body + 51);
    if (reason != REASON_LSP && reason != REASON_ADL) {
      throw new StarbaseProtocolException("invalid PositionMoved reason: " + reason);
    }
  }

  public static long timestampNanos(ByteBuffer buffer, int offset) {
    return buffer.getLong(body(offset));
  }

  public static long execId(ByteBuffer buffer, int offset) {
    return buffer.getLong(body(offset) + 8);
  }

  public static long instrumentId(ByteBuffer buffer, int offset) {
    return buffer.getLong(body(offset) + 16);
  }

  public static long matchId(ByteBuffer buffer, int offset) {
    return buffer.getLong(body(offset) + 24);
  }

  public static long priceMantissa(ByteBuffer buffer, int offset) {
    return Price9Codec.mantissa(buffer, body(offset) + 32);
  }

  public static long quantityMantissa(ByteBuffer buffer, int offset) {
    return Decimal72Codec.mantissa(buffer, body(offset) + 40);
  }

  public static int quantityExponent(ByteBuffer buffer, int offset) {
    return Decimal72Codec.exponent(buffer, body(offset) + 40);
  }

  public static int side(ByteBuffer buffer, int offset) {
    return buffer.get(body(offset) + 49);
  }

  public static int role(ByteBuffer buffer, int offset) {
    return buffer.get(body(offset) + 50);
  }

  public static int reason(ByteBuffer buffer, int offset) {
    return buffer.get(body(offset) + 51);
  }

  private static int body(int offset) {
    return offset + SessionCodecSupport.BODY_OFFSET;
  }

  private static void requireTemplate(ByteBuffer buffer, int offset) {
    int actual = TcpHeaderCodec.messageTypeId(buffer, offset);
    if (actual != TEMPLATE_ID) {
      throw new StarbaseProtocolException(
          "expected PositionMoved template " + TEMPLATE_ID + " but received " + actual);
    }
  }

  private static void requireRequiredLong(long value, String field) {
    if (value == Long.MIN_VALUE) {
      throw new StarbaseProtocolException("null PositionMoved " + field);
    }
  }

  private static void requirePositiveDecimal(ByteBuffer buffer, int offset, String field) {
    long mantissa = Decimal72Codec.mantissa(buffer, offset);
    int exponent = Decimal72Codec.exponent(buffer, offset);
    if (mantissa == Decimal72Codec.NULL_MANTISSA
        || exponent == Decimal72Codec.NULL_EXPONENT
        || mantissa <= 0) {
      throw new StarbaseProtocolException("invalid PositionMoved " + field);
    }
  }

  private PositionMovedDecoder() {}
}
