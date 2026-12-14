# Starbase protocol source review

Last full audit `2026-12-14` covering every source in both tables plus the published MD SDK
2.0 and upcoming OE v24–v25 references. Checked-in schemas and the template map are in
[schema-manifest.md](schema-manifest.md); mutable state is in
[implementation-status.md](implementation-status.md).

## Current source state

- Production OE XML is schema `2101` / version **`23`** / semantic `1.5` (live since
  `2026-12-08`).
- Testnet OE XML is schema `2101` / version **`25`** / semantic `1.5` (v24 on testnet since
  `2026-11-24`, v25 since `2026-12-04`; production release scheduled `2026-12-15`).
- Production and testnet MD XMLs are byte-identical: schema `2102` / version **`2`** /
  semantic `1.0` (live since `2026-11-10`).
- The latest dated changelog entry is `2026-12-15` (OE v24/v25, additive), followed by
  `2026-12-08` (OE v23 `SPEED_BUMPED`), `2026-11-18` (`sortOrderId` assigned on rest),
  `2026-11-12` (PM open-order size reject code `28`), `2026-11-10` (MD v2 delayed Block RFQ
  and SMP across Members), and `2026-10-29` (OE v22 liquidation notifications and staggered
  weekly sequence reset).
- The order-entry SDK is still v14 and cannot establish v17–v25 semantics. The market-data
  SDK is updated to `2.0` (schema v2). The legacy XML bundle (OE v12), legacy SDK (0.5.1,
  schema v11), and historical OE XMLs are audit inputs only, never sources for current
  layouts.
- Markdown pages on `docs.deribit.com` now carry a site-wide YAML frontmatter and
  `llms.txt` header, changing their SHA-256 even where prose did not change.
- **XML governs wire layout when prose differs.** Two prose tables use 1-based bit numbers
  ("bit 3") where the XML defines 0-indexed bit `2` (mask `0x04`): MD `TradeFlags.wasDelayed`
  (confirmed in MD SDK 2.0 `value & 4`) and OE `FillFlags.isLiquidation`.

## Authoritative downloads and SHA-256

Hashes cover the direct XML/JSON/archive/PCAP bytes and the indicated Markdown
representations as downloaded on `2026-12-14`, not rendered HTML.

| Source and reviewed result | Download URL | SHA-256 |
| --- | --- | --- |
| Production order-entry XML: schema 2101/v23/semantic 1.5 | https://docs.deribit.com/specifications/deribit-sbe-xmls/deribit-sbe-order-api.xml | `757731EA9553B66B630B9A5623D8BFA4C1093CFC65F6B9C3E4D76142B431BE75` |
| Testnet order-entry XML: schema 2101/v25/semantic 1.5 (upcoming prod 2026-12-15) | https://docs.deribit.com/specifications/deribit-sbe-xmls/deribit-sbe-order-api-testnet.xml | `4564E8D2E2B56B17663C0FAB61C8CF0E6BB1E302E9F302BB23CACB9372941D7D` |
| Production market-data XML: schema 2102/v2/semantic 1.0 | https://docs.deribit.com/specifications/deribit-sbe-xmls/deribit-sbe-market-data-api.xml | `AC5FBE5B93F9CE94A71A10FAD1B2E0A99C3AC9A018527DF22FCCFB09723891AA` |
| Testnet market-data XML: byte-identical to production | https://docs.deribit.com/specifications/deribit-sbe-xmls/deribit-sbe-market-data-api-testnet.xml | `AC5FBE5B93F9CE94A71A10FAD1B2E0A99C3AC9A018527DF22FCCFB09723891AA` |
| Legacy XML bundle: older OE v12, audit input only | https://statics.deribit.com/files/deribit-sbe-xmls.zip | `4B21E0F317B0C62BFDD3C77E0BC125EFD043A71493406FC45A3A00CE64297B42` |
| Starbase REST OpenAPI: OpenAPI 3.0.3/API 2.0 | https://docs.deribit.com/specifications/starbase_rest_openapi.json | `6BA4E1D91DC5AD9B5A0522827FAA0D79AA3CBAC79B1FEA0A3FBAEE08F0283F53` |
| REST Order Gateway Authentication | https://docs.deribit.com/starbase/rest-authentication.md | `547DA90B08D8D0E8041F8AB7BC63C98FFD48528CA536FDA5F43EDD35796DD91B` |
| REST Get Open Orders | https://docs.deribit.com/api-reference/trading/get-open-orders.md | `DE1242E0565AE78FB187F67E8D1862306CB416E25792DC5CDF3CDA99214DFC71` |
| REST List Instruments | https://docs.deribit.com/api-reference/market-data/list-instruments.md | `B3B0E67CA16B308716A5A6EBC4C6114F4E5B3E457EE51A0AD3EDDFB548444D09` |
| REST Mass Cancel | https://docs.deribit.com/api-reference/portfolio-management/mass-cancel.md | `C810D6418C96C4C0F2346B37E8E08E6C360E49D356E400FA72A3E76D9C6CEA47` |
| REST Lock Portfolio | https://docs.deribit.com/api-reference/portfolio-management/lock-portfolio.md | `D495F68E5F93A31C5EC2DE6F44737E7370A83A95AD8F9CA42C877F911301119D` |
| REST Unlock Portfolio | https://docs.deribit.com/api-reference/portfolio-management/unlock-portfolio.md | `53596B430A512A6CC6717DE100E8C4D7CBADE4F558CC91C91657B60358B7310D` |
| Binary API Reference | https://docs.deribit.com/starbase/binary-api-reference.md | `092ADAE546178D4BF99C1DFBDDD9ED6CC30ED129D11600F88AFCCFA812A06904` |
| Starbase changelog | https://docs.deribit.com/changelogs/starbase.md | `9CE14FB6ECC287EABDDC276839DCCBEA2ECCDAB45DFAE054BCE4918710E8C004` |
| Order-entry SDK: v14/semantic 1.5, audit input only | https://docs.deribit.com/starbase/starbase-deribit-order-sdk-14.0.zip | `25B23E41E1FB92E290DD6D4E4124A9A69C2E215274C6957C22DE4BCFB8D6392D` |
| Market-data SDK: v2/semantic 1.0 | https://docs.deribit.com/starbase/starbase-deribit-md-sdk-2.0.zip | `78D02C084A3DB038BEF9FFE11BD3A1952325570A3774F94AB8711BEDA75E0B31` |
| Legacy Market-data SDK: v1/semantic 1.0, unchanged | https://docs.deribit.com/starbase/starbase-deribit-md-sdk-1.0.zip | `6E235798278243307F57EE88F2E11FBE7C01B24E6423D08149D6881F48446EC4` |
| Legacy SDK: 0.5.1, schema v11, audit input only | https://statics.deribit.com/files/starbase-deribit-sdk.zip | `57BB9D0861943F88D7B5A8FCE2D4DF7F19EE66AB7C8E8DB98C39A1C1C96BFC8C` |
| Official market-data PCAP: 5,344,700 bytes | https://statics.deribit.com/files/starbase-market-data.pcap | `980B9D78E46057A5271CB1F99184A82920A5964A0DA959276FACAF4FC8F869CF` |

Additional behavior references checked in the same audit:

| Source | Download URL | SHA-256 |
| --- | --- | --- |
| Cancelling an Order | https://docs.deribit.com/starbase/cancelling-order.md | `B533B5E0D1418FA21FE5009CD2A4AD321A242E05C1404FD718D6C4E5F46686E1` |
| Unsolicited Events | https://docs.deribit.com/starbase/unsolicited-events.md | `3AE6227EA29237A13312FB2F7EEA7AD1298BD0E121215FE2CF7C9B452D5F3EF7` |
| Placing a New Order | https://docs.deribit.com/starbase/placing-new-order.md | `D382C24C1ED780EF104E8D6873C0B6AEFDBE000B46F53AF00084D722D80A192B` |
| API Rate Limits | https://docs.deribit.com/starbase/api-rate-limits.md | `0823A66BE3D44D94559991954FFA2EF000E40D16B0A5E89D5CBAF1FEE4E2BFE7` |
| Trades | https://docs.deribit.com/starbase/trades.md | `DCB338251A5A4ECA2304016AB27F48F44AFA8B2FD40C7BCE939EF8D177E7D570` |
| Session Messages | https://docs.deribit.com/starbase/session-messages.md | `92DB913B392615185093B673D25CB30074637E821897275E143DE394B1D14AB1` |
| Amending an Order | https://docs.deribit.com/starbase/amending-order.md | `4F23155448149A60E02AFD2FAEF820DDC959DB7993DB941489AAFA4878F8283C` |
| Order Book Maintenance | https://docs.deribit.com/starbase/order-book-maintenance.md | `E5ADEA387E0490BAB5FC118AF10AEBEAA0C4D75862943FBD8951AF7E75C25C31` |
| Reference Data | https://docs.deribit.com/starbase/reference-data.md | `781B6B99939DDE5D2FEE460308626D16D1CF70AE60462B28CAA8CACC74D32312` |
| Upcoming Binary API Reference (v25) | https://docs.deribit.com/starbase/upcoming/binary-api-reference.md | `9176133CA1F3E98D5F9B78CDA372626AF81ED0210DC070336364E32F74E42D12` |
| Upcoming Unsolicited Events (v25) | https://docs.deribit.com/starbase/upcoming/unsolicited-events.md | `371650ACC2F371DE6869299D8C0578463338C34B46C74A129A0DE206AAA877FB` |
| Upcoming Speed Bumps (v23) | https://docs.deribit.com/starbase/upcoming/speed-bumps.md | `BE6DA923707BF9D162E04008E40397CA4F71CA7516BAE6A1B5F284E08175FE91` |

Related concept references: [overview](https://docs.deribit.com/starbase/overview),
[connectivity guidance](https://docs.deribit.com/starbase/connectivity-best-practices),
[gateway connectivity](https://docs.deribit.com/starbase/gateway-connectivity),
[multicast channels](https://docs.deribit.com/starbase/multicast-channels),
[subscription guide](https://docs.deribit.com/starbase/multicast-subscription-guide),
[retransmit](https://docs.deribit.com/starbase/retransmit-gateway), and
[mass cancel](https://docs.deribit.com/starbase/mass-cancel).

## Order-entry semantics

The target pin is OE **v25** (sourced from the official testnet v25 XML
`deribit-sbe-order-api-testnet.xml` ahead of the scheduled `2026-12-15` production
promotion; re-verify byte-for-byte against `deribit-sbe-order-api.xml` once promoted). The
assembled lifecycle negotiates v25 and requires `LogonConf` to echo v25. The negotiated
`Logon`/`LogonConf.schemaVersion` is the session ceiling. Each server message's header
`version` is instead the newest version at which that message changed, capped at the
ceiling. A v25 session can therefore receive `LogonConf` at header v12, `Heartbeat` at v0,
`CancelOrderResponse` at v16, `PositionMoved` at v22, rejects at v23,
`NewOrderResponse`/`AmendOrderResponse`/`OrderPlaced`/`OrderFillsContinued` at v24, and
`OrdersCanceled` at v25. Keep per-message floors and exact body/group validation; versions
above the ceiling fail closed. Per-version layout changes are listed in the
[schema manifest](schema-manifest.md#order-entry-schema-changes).

- **v25 `OrdersCanceled` (310) cancel source.** At header v25+, `OrdersCanceled` appends
  optional `cancelCorrelationId` (`int64`, offset 17, null `Long.MIN_VALUE`) and
  `cancelApiKeyId` (`int32`, offset 25, null `Integer.MIN_VALUE`), growing its root block
  from 17 to 29 bytes before the unchanged `orders` group. Both fields identify the cancel
  request behind a cross-session cancel (`cancelReason = 12`) and are null on mass cancels,
  MMP triggers, disconnects, expiries, and liquidations.
- **v24 multi-part fill messages.** `NewOrderResponse` (200), `AmendOrderResponse` (210),
  and `OrderPlaced` (312) append `messageFlags` (`MultiPartEventFlags`, `uint8`, bit 0
  `isLastMessage`, reserved bits rejected) at header v24+ before their `fills`/`legs`
  groups. When `isLastMessage` is unset, the first message carries the final order state and
  the first chunk of fills, and remaining fills follow immediately on the same session in
  one or more `OrderFillsContinued` (316, 49-byte root block, version floor 24) messages for
  the same `orderId`/`clientOrderId`/`correlationId`/`instrumentId`/`timestamp`. The
  assembled lifecycle holds order status finalization, correlation completion, and
  `orderEvents` publication until the `isLastMessage = 1` continuation matches the exact
  fill total; orphan, empty, mismatched, interleaved, or under/over-filled continuations
  fail the session closed. `MassQuoteFillsContinued` (318, floor 24) is recognized by
  dispatch and fails closed because mass quote remains out of scope.

- **v23 `SPEED_BUMPED` (34) and v20–v21 rejects.** Amending a speed-bumped order
  (`orderState = 4`) is now rejected with `OrderRejectReason.SPEED_BUMPED` (34); the order
  stays queued unchanged. Reason 34 is sent regardless of negotiated session version.
  `OrderRejectReason` now spans 0–34 (adding `32 = PORTFOLIO_INSTRUMENT_NOT_ALLOWED`,
  `33 = MMP_REQUIRED`, `34 = SPEED_BUMPED`); 35 and above fail closed. `SessionRejectReason`
  now spans 1–7 (`7 = MESSAGE_NOT_PERMITTED`).
- **v22 opt-in liquidation notifications.** `Logon` appends `liquidationNotifications`
  (`Bool`, body offset 68, body length 68 → 69 bytes). Setting it with `schemaVersion < 22`
  is rejected. Sessions that do not opt in (`false`, default) receive no liquidation
  notifications; any unexpected `PositionMoved` (330) or `OrderFilled` carrying
  `FillFlags.isLiquidation` (XML bit 2, mask `0x04`) fails closed. Opted-in sessions receive
  portfolio-wide liquidation fills (in `OrderFilled`, potentially mixed with own fills in the
  same message) and `PositionMoved` (330) for LSP/ADL moves (`role`: `1=TAKER`, `2=MAKER`;
  `reason`: `1=LSP`, `2=ADL`). Both arrive on every opted-in session of the portfolio, so
  paired A/B sessions must deduplicate by `matchId`.
- **Staggered weekly `SEQUENCE_RESET`.** A-side gateways reset Saturday ~11:55 US Central;
  B-side gateways reset ~12:00 US Central. Sessions disconnect with `LoggedOut` carrying
  exact reason `SEQUENCE_RESET` and must reconnect with `resetSeqNum=1` (affecting only the
  resetting side's sequence numbers, while keeping all readiness and REST reconciliation
  gates closed until recovered).
- **v19 flag echo.** `NewOrderResponse` echoes the submitted `OrderFlags` (bits 0–5 known,
  6–15 reserved and rejected). A differing v19+ echo fails the session closed before
  placement, fill, or event publication.
- **v17 cancellation routing.** When another session cancels an order, a submitting session
  negotiated at v17 or later receives unsolicited `OrdersCanceled` (310); the cancelling
  session receives `CancelOrderResponse` (220).
- **v16 cancel quantities.** Leaves quantity is `quantity - totalFilled`; mismatches fail
  closed without synthesizing fills.

The XML has no per-order reduce-only field: reject the semantics or route the whole
operation through the configured standard backend. Mass quote, FIX, FIX Drop Copy,
generated codecs, and runtime XML parsing remain out of scope.

## Exact REST/SBE identity clarification

The formal Deribit support clarification supplied by the requester on `2026-08-27` resolves
`SPEC-01`. Starbase REST `GET /api/v2/private/get_open_orders` returns the exact SBE
`orderId` as a base-10 JSON string in `order_id`; it is not a UUID. The representative value
`"215074398825086978"` parses directly with `Long.parseLong`. Deribit identified the
OpenAPI's UUID wording, still present, as a documentation error. The currency-prefixed
legacy `order_id` is separate and has no conversion to the SBE ID.

Missing, malformed, out-of-range, SBE-null-sentinel, duplicate, or ambiguous identities keep
recovery and readiness closed. Never use UUID conversion, instrument/side/price/amount/time
tuples, or labels.

## REST contract and unresolved authentication

The authentication guide still specifies HTTP Basic on every request; the OpenAPI still
specifies Bearer on private endpoints and no authentication on public instruments. Requests
use plain HTTP over private connectivity. The existing OpenAPI-shaped behavior stays
isolated until formal clarification or private live evidence; readiness is never guessed open.

The five implemented calls remain HTTP `GET` with JSON-RPC 2.0 envelopes:
`/api/v2/public/get_instruments`, `/api/v2/private/get_open_orders`,
`/api/v2/private/cancel_all`, `/api/v2/private/lock_portfolio`, and
`/api/v2/private/unlock_portfolio`. `get_starbase_risk_limits` remains out of scope.

- OpenAPI descriptions updated on `2026-11-12` to note `ORDER_SIZE_LIMIT_EXCEEDED` (28) on
  PM open-order limits and clarified `qty_tick_size` vs `contract_size` and `currency=any`;
  no wire fields changed on our five endpoints.
- `speed-bumps.md` notes a speed-bumped order may temporarily appear with
  `order_state = "speed_bumped"` when querying open orders, whereas the OpenAPI `Order`
  schema still enumerates only `"open"`. Kept as an open observation pending live evidence.
- Gateway/multicast docs list an `RWA` gateway pair, whereas REST OpenAPI `product_group`
  still enumerates `BTC`, `ETH`, `TIER_2`, `TIER_3`.

## Market-data notes

MD **v2** (live on production and testnet since `2026-11-10`) bumps the message header
`version` on all MD messages to `2` and adds delayed Block RFQ publication fields to
`BlockTrade` (33):

- `BlockTrade` (33) grows from 78 to 88 body bytes (`messageLength` 94/96 → 104 bytes,
  8-byte aligned): `padding2` (`int16` at body offset 78, ignored) and optional
  `executionTimestamp` (`TimestampNanos`, `int64` at body offset 80, null `Long.MIN_VALUE`).
- `TradeFlags` adds `wasDelayed` at XML bit 2 (mask `0x04`), valid only on v2 `BlockTrade`
  messages. When `wasDelayed` is set, `executionTimestamp` holds execution time and header
  `transactTime` holds publication time; when unset, `executionTimestamp` is null
  (`Long.MIN_VALUE`).
- `sortOrderId` (`2026-11-18`) is assigned when an order rests, strictly increasing but
  non-consecutive (typically differing by 2); priority uses `sortOrderId` ordering only.
- `trades.md` still does not state which `instrumentId` a combo synthetic-leg `Trade` (31)
  carries; the existing summary-instrument check remains unchanged pending clarification or
  live evidence.
- The unchanged official PCAP uses MD header version 0 and has no templates 12/14/15/33 and
  no trades; golden/boundary fixtures cover those layouts and v0–v2 compatibility.
