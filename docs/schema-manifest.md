# Starbase schema manifest

Checked-in pins and implemented templates as of the 2026-12-14 audit. Source URLs, hashes,
and protocol semantics are in [protocol-source-review.md](protocol-source-review.md).

## Checked-in reference pins

| Schema | ID | Version | Semantic version | Checked-in reference | SHA-256 |
| --- | ---: | ---: | ---: | --- | --- |
| Order entry | 2101 | 25 | 1.5 | `src/main/resources/schema/deribit-sbe-order-api.xml` | `4564E8D2E2B56B17663C0FAB61C8CF0E6BB1E302E9F302BB23CACB9372941D7D` |
| Market data | 2102 | 2 | 1.0 | `src/main/resources/schema/deribit-sbe-market-data-api.xml` | `AC5FBE5B93F9CE94A71A10FAD1B2E0A99C3AC9A018527DF22FCCFB09723891AA` |

The checked-in MD XML is byte-identical to both production and testnet. The checked-in OE
XML is byte-identical to the official testnet `v25` XML (scheduled for production promotion
`2026-12-15`; re-verify against the production URL once promoted). XML files are
reference-only; production codecs are hardcoded and bounds-checked, never generated or
runtime-parsed. `.gitattributes` forces LF on the pinned XMLs so their hashes survive
Windows checkouts.

## Order-entry schema changes

Changes relative to the legacy inputs (XML bundle v12, SDK v11). `OrderId` and
`ClientOrderId` remain `int64`.

| Version | Change |
| --- | --- |
| v12–v15 | `Logon`/`LogonConf` schema negotiation; session-wide `Logon.cancelOnDisconnect` (field 68); `SessionReject` `GATEWAY_NOT_ACTIVE` (6); `OrderRejectReason.MMP_MIN_FREEZE_TIME_NOT_ELAPSED` (30); `MassQuoteRejectReason` value 9 (mass quote not implemented) |
| v16 | `CancelOrderResponse` (220) appends required `quantity` and `totalFilled` `Decimal72` at body offsets 56 and 65 (body 56 → 74 bytes) |
| v17 | No layout change; cross-session cancellation sends unsolicited `OrdersCanceled` to the submitting session |
| v18 | `OrderRejectReason.CANCEL_ONLY` (31) |
| v19 | `NewOrderResponse` (200) `flags` (`OrderFlags`, uint16, id 96) at root offset 94 (root block 94 → 96 bytes), before the unchanged groups |
| v20 | `OrderRejectReason.PORTFOLIO_INSTRUMENT_NOT_ALLOWED` (32); `MassQuoteRejectReason` value 10 (mass quote not implemented) |
| v21 | `SessionRejectReason.MESSAGE_NOT_PERMITTED` (7); `OrderRejectReason.MMP_REQUIRED` (33) |
| v22 | `Logon` (1) appends `liquidationNotifications` (`Bool`, id 69) at body offset 68 (body 68 → 69 bytes); `FillFlags.isLiquidation` (XML bit 2, mask `0x04`); new `PositionMoved` (330, 52-byte body) with `PositionMoveRole` (`TAKER=1`, `MAKER=2`) and `PositionMoveReason` (`LSP=1`, `ADL=2`) |
| v23 | `OrderRejectReason.SPEED_BUMPED` (34), sent on speed-bumped amends regardless of negotiated version |
| v24 | `NewOrderResponse` (200), `AmendOrderResponse` (210), and `OrderPlaced` (312) append `messageFlags` (`MultiPartEventFlags`, uint8, bit 0 `isLastMessage`) at the end of their root blocks (96 → 97, 93 → 94, 88 → 89 bytes) before unchanged groups; new `OrderFillsContinued` (316, 49-byte root block + `fills`/`legs` groups) and `MassQuoteFillsContinued` (318, mass quote not implemented) |
| v25 | `OrdersCanceled` (310) appends optional `cancelCorrelationId` (`int64`, offset 17, null `Long.MIN_VALUE`) and `cancelApiKeyId` (`int32`, offset 25, null `Integer.MIN_VALUE`), growing its root block from 17 to 29 bytes before the unchanged `orders` group |

## Market-data templates

| Template ID | Message | Hardcoded codec | Golden/bounds test |
| ---: | --- | --- | --- |
| 10 | InstrumentDefinition | `InstrumentDefinitionDecoder` | `ReferenceDataDecodersTest` |
| 11 | IndexDefinition | `IndexDefinitionDecoder` | `ReferenceDataDecodersTest` |
| 12 | IndexInfo | `IndexInfoDecoder` | `ReferenceDataDecodersTest` |
| 14 | InstrumentInfo | `InstrumentInfoDecoder` | `ReferenceDataDecodersTest` |
| 15 | InstrumentRef | `InstrumentRefDecoder` | `ReferenceDataDecodersTest` |
| 16 | InstrumentStatusUpdate | `InstrumentStatusUpdateDecoder` | `ReferenceDataDecodersTest` |
| 20 | BidPut | `BidPutDecoder` | `BookPutDecodersTest` |
| 21 | AskPut | `AskPutDecoder` | `BookPutDecodersTest` |
| 22 | BidQtyReduced | `BidQtyReducedDecoder` | `BookMutationDecodersTest` |
| 23 | AskQtyReduced | `AskQtyReducedDecoder` | `BookMutationDecodersTest` |
| 24 | BidDelete | `BidDeleteDecoder` | `BookMutationDecodersTest` |
| 25 | AskDelete | `AskDeleteDecoder` | `BookMutationDecodersTest` |
| 30 | TradeSummary | `TradeSummaryDecoder` | `TradeDecodersTest` |
| 31 | Trade | `TradeDecoder` | `TradeDecodersTest` |
| 33 | BlockTrade | `BlockTradeDecoder` | `TradeDecodersTest` |
| 100 | SnapshotHeader | `SnapshotHeaderDecoder` | `SnapshotDecodersTest` |
| 101 | SnapshotTrailer | `SnapshotTrailerDecoder` | `SnapshotDecodersTest` |
| 119 | EndOfCycle | `EndOfCycleDecoder` | `SnapshotDecodersTest` |
| 200 | RetransmitRequest | `RetransmitRequestEncoder` | `RetransmitCodecsTest` |
| 202 | RetransmitReject | `RetransmitRejectDecoder` | `RetransmitCodecsTest` |

Common framing/dispatch tests: `TcpHeaderCodecTest`, `UdpPacketHeaderCodecTest`,
`MarketDataMessageHeaderCodecTest`, and `TemplateDispatchTest`. Every template in the pinned
MD schema has a codec; a datagram carrying a template outside it is counted as an unknown
template and fails the assembly closed until restart.

`BlockTrade` (33) is a 78-byte root block at header v0/v1 (accepted unpadded at 94 bytes
or zero-padded to 96 bytes) and an 88-byte root block at header v2 (`messageLength = 104`,
8-byte aligned):

| Offset | Field | Type |
| ---: | --- | --- |
| 0 | `matchId` | int64 |
| 8 | `instrumentId` | int64 |
| 16 | `blockTradeId` | int64 |
| 24 | `blockRfqId` | optional int64 (null `Long.MIN_VALUE`) |
| 32 | `fillQtyMantissa` | int64 |
| 40 | `fillPrice` | `Price9` |
| 48 | `markPrice` | `Price9` |
| 56 | `indexPrice` | `Price9` |
| 64 | `impliedVolatility` | optional double (null NaN) |
| 72 | `takerFlags` | `TradeFlags` uint32 (`isSell`=bit 0, `isLiquidation`=bit 1, `wasDelayed`=bit 2 at v2+) |
| 76 | `numberOfLegs` | uint16 |
| 78 | `padding2` | int16 (v2+, ignored) |
| 80 | `executionTimestamp` | optional `TimestampNanos` int64 (v2+, non-null iff `wasDelayed`=1) |

## Order-entry templates

Encoders stamp v25, and the lifecycle requires `LogonConf.schemaVersion` to echo v25. The
dispatcher accepts each template's schema-derived version floor through the v25 ceiling
with exact lengths and bounds checks; for example `LogonConf`, `Heartbeat`, and
`OrderPlaced` accept header stamps 12, 0, and 8. Notable layouts:

- `Logon` has a 68-byte body below header v22 and a 69-byte body at v22–v25 (`messageLength`
  100 → 101, both 8-byte aligned to 104 bytes) appending `liquidationNotifications`;
  `LogonConfirmation` keeps its 6-byte body.
- `SessionReject` accepts `RejectReason` 1–7 (`MESSAGE_NOT_PERMITTED`).
- `CancelOrderResponse` is exactly 56 bytes through v15 and 74 bytes at v16–v25 with
  non-null `quantity` and `totalFilled`.
- `NewOrderResponse` has a 94-byte root block through header v18, 96 bytes at v19–v23 with
  echoed `flags` (bits 0–5 known, reserved bits fail closed), and 97 bytes at v24–v25
  appending `messageFlags` (`isLastMessage` bit 0, reserved bits fail closed) before the
  `fills` (25-byte entries) and `legs` (34-byte entries) groups.
- `AmendOrderResponse` has a 93-byte root block through header v23 and 94 bytes at v24–v25
  appending `messageFlags` before unchanged `fills`/`legs` groups.
- `NewOrderReject`/`AmendOrderReject` accept `OrderRejectReason` 0–34 (`SPEED_BUMPED`).
- `OrderFilled` (300) accepts `FillFlags.isLiquidation` (bit 2, mask `0x04`) at header
  v22–v25 and rejects it below v22.
- `OrdersCanceled` (310) has a 17-byte root block through header v24 and a 29-byte root
  block at v25 appending optional `cancelCorrelationId` (offset 17) and `cancelApiKeyId`
  (offset 25) before the unchanged `orders` group.
- `OrderPlaced` (312) has an 88-byte root block at header v8–v23 and an 89-byte root block
  at v24–v25 appending `messageFlags` before unchanged `fills`/`legs` groups.
- `OrderFillsContinued` (316, header v24–v25) has a 49-byte root block (`timestamp` 0,
  `execId` 8, `clientOrderId` 16, `correlationId` 24, `orderId` 32, `instrumentId` 40,
  `messageFlags` 48) followed by `fills` (25-byte entries) and `legs` (34-byte entries).
- `PositionMoved` (330, header v22–v25) is a 52-byte root block (`messageLength = 84`,
  8-byte aligned to 88 bytes): `timestamp` (0), `execId` (8), `instrumentId` (16),
  `matchId` (24), `price` (`Price9`, 32), `quantity` (`Decimal72`, 40), `side` (49: `1` BUY,
  `-1` SELL), `role` (50: `1` TAKER, `2` MAKER), `reason` (51: `1` LSP, `2` ADL).

| Template ID | Message | Hardcoded codec(s) | Golden/bounds test |
| ---: | --- | --- | --- |
| 1 | Logon | `LogonEncoder`, `LogonDecoder` | `SessionCodecsTest` |
| 2 | LogonConfirmation | `LogonConfirmationCodec` | `SessionCodecsTest` |
| 4 | Logout | `LogoutCodec` | `SessionCodecsTest` |
| 5 | LoggedOut | `LoggedOutCodec` | `SessionCodecsTest` |
| 10 | Heartbeat | `HeartbeatCodec` | `SessionCodecsTest` |
| 11 | TestRequest | `TestRequestCodec` | `SessionCodecsTest` |
| 20 | ResendRequest | `ResendRequestCodec` | `SessionCodecsTest` |
| 21 | GapFill | `GapFillEncoder`, `GapFillDecoder` | `SessionCodecsTest` |
| 30 | SessionReject | `SessionRejectEncoder`, `SessionRejectDecoder` | `SessionCodecsTest` |
| 100 | NewOrderRequest | `NewOrderRequestEncoder`, `NewOrderRequestDecoder` | `NewOrderCodecsTest` |
| 110 | AmendOrderRequest | `AmendOrderRequestEncoder`, `AmendOrderRequestDecoder` | `AmendOrderCodecsTest` |
| 120 | CancelOrderRequest | `CancelOrderRequestEncoder`, `CancelOrderRequestDecoder` | `CancelOrderCodecsTest` |
| 125 | CancelOrderByIdRequest | `CancelOrderByIdRequestEncoder`, `CancelOrderByIdRequestDecoder` | `CancelOrderCodecsTest` |
| 140 | MassCancelRequest | `MassCancelRequestEncoder`, `MassCancelRequestDecoder` | `CancelOrderCodecsTest` |
| 200 | NewOrderResponse | `NewOrderResponseDecoder` | `NewOrderCodecsTest` |
| 202 | NewOrderReject | `NewOrderRejectDecoder` | `NewOrderCodecsTest` |
| 210 | AmendOrderResponse | `AmendOrderResponseDecoder` | `AmendOrderCodecsTest` |
| 212 | AmendOrderReject | `AmendOrderRejectDecoder` | `AmendOrderCodecsTest` |
| 220 | CancelOrderResponse | `CancelOrderResponseDecoder` | `CancelOrderCodecsTest` |
| 222 | CancelOrderReject | `CancelOrderRejectDecoder` | `CancelOrderCodecsTest` |
| 240 | MassCancelResponse | `MassCancelResponseDecoder` | `CancelOrderCodecsTest` |
| 242 | MassCancelReject | `MassCancelRejectDecoder` | `CancelOrderCodecsTest` |
| 300 | OrderFilled | `OrderFilledDecoder` | `OrderLifecycleCodecsTest` |
| 310 | OrdersCanceled | `OrdersCanceledDecoder` | `OrderLifecycleCodecsTest` |
| 312 | OrderPlaced | `OrderPlacedDecoder` | `OrderLifecycleCodecsTest` |
| 316 | OrderFillsContinued | `OrderFillsContinuedDecoder` | `OrderLifecycleCodecsTest` |
| 330 | PositionMoved | `PositionMovedDecoder` | `OrderLifecycleCodecsTest` |

`OrderEntryMessageDispatcherTest` proves pre-callback validation of all 27 layouts. Other
schema template IDs fail closed; recognition by `OrderEntryTemplateDispatch` does not imply
codec or behavior support.

## Official market-data replay fixture

`https://statics.deribit.com/files/starbase-market-data.pcap`, checked in as
`src/test/resources/pcap/starbase-market-data.pcap` (5,344,700 bytes, SHA-256
`980B9D78E46057A5271CB1F99184A82920A5964A0DA959276FACAF4FC8F869CF`).

- `OfficialPcapReplayTest` sends all 13,306 packets/37,745 messages through
  `MarketDataPacketDispatcher` and checks packet/template/channel counts plus first
  instrument/snapshot facts against `starbase-market-data.trace`.
- `PcapToChannelsReplayTest` on channel 44853 yields 2,115 reference and 861 coherent book
  callbacks, hash `7987323303025136854`, zero trades, and a ready final book.
- The capture uses MD header version 0 where the pin is 2; production accepts 0–2 and
  rejects later versions. Zero-filled eight-byte padding is validated byte-for-byte.
- The capture has no templates 12, 14, 15, or 33 and no trades; `ReferenceDataDecodersTest`
  and `TradeDecodersTest` cover those layouts.
