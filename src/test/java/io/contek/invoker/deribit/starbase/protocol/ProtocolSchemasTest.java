package io.contek.invoker.deribit.starbase.protocol;

import static io.contek.invoker.deribit.starbase.testutil.TestAssertions.assertEquals;
import static io.contek.invoker.deribit.starbase.testutil.TestAssertions.assertNotNull;
import static io.contek.invoker.deribit.starbase.testutil.TestAssertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public final class ProtocolSchemasTest {

  public void testPinnedSchemasMatchReviewedResources() throws IOException, NoSuchAlgorithmException {
    assertSchema(
        ProtocolSchemas.ORDER_ENTRY,
        2101,
        25,
        "1.5",
        "4564E8D2E2B56B17663C0FAB61C8CF0E6BB1E302E9F302BB23CACB9372941D7D");
    assertSchema(
        ProtocolSchemas.MARKET_DATA,
        2102,
        2,
        "1.0",
        "AC5FBE5B93F9CE94A71A10FAD1B2E0A99C3AC9A018527DF22FCCFB09723891AA");
    assertTrue(ProtocolSchemas.ORDER_ENTRY_SOURCE_URL.endsWith("deribit-sbe-order-api.xml"));
    assertTrue(ProtocolSchemas.MARKET_DATA_SOURCE_URL.endsWith("deribit-sbe-market-data-api.xml"));
    assertEquals("2026-12-14", ProtocolSchemas.REVIEW_DATE);
  }

  private static void assertSchema(
      ProtocolSchema schema,
      int schemaId,
      int version,
      String semanticVersion,
      String sha256)
      throws IOException, NoSuchAlgorithmException {
    assertEquals(schemaId, schema.schemaId());
    assertEquals(version, schema.version());
    assertEquals(semanticVersion, schema.semanticVersion());
    assertEquals(sha256, schema.sha256());
    try (InputStream input = ProtocolSchemasTest.class.getResourceAsStream(schema.resourcePath())) {
      assertNotNull(input, schema.resourcePath());
      assertEquals(sha256, HexFormat.of().withUpperCase().formatHex(
          MessageDigest.getInstance("SHA-256").digest(input.readAllBytes())));
    }
  }
}
