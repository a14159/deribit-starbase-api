package io.contek.invoker.deribit.starbase.protocol;

/** Pinned protocol source metadata. XML resources are reference/test inputs, never runtime codecs. */
public final class ProtocolSchemas {

  public static final String REVIEW_DATE = "2026-12-14";
  public static final String SOURCE_BUNDLE_URL =
      "https://statics.deribit.com/files/deribit-sbe-xmls.zip";
  public static final String ORDER_ENTRY_SOURCE_URL =
      "https://docs.deribit.com/specifications/deribit-sbe-xmls/deribit-sbe-order-api.xml";
  public static final String MARKET_DATA_SOURCE_URL =
      "https://docs.deribit.com/specifications/deribit-sbe-xmls/deribit-sbe-market-data-api.xml";

  public static final ProtocolSchema ORDER_ENTRY =
      new ProtocolSchema(
          2101,
          25,
          "1.5",
          "/schema/deribit-sbe-order-api.xml",
          "4564E8D2E2B56B17663C0FAB61C8CF0E6BB1E302E9F302BB23CACB9372941D7D");

  public static final ProtocolSchema MARKET_DATA =
      new ProtocolSchema(
          2102,
          2,
          "1.0",
          "/schema/deribit-sbe-market-data-api.xml",
          "AC5FBE5B93F9CE94A71A10FAD1B2E0A99C3AC9A018527DF22FCCFB09723891AA");

  private ProtocolSchemas() {}
}
