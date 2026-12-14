# Starbase implementation status and restart handoff

Canonical mutable state. Durable rules live in
[implementation-contract.md](implementation-contract.md); source pins and protocol semantics
in [protocol-source-review.md](protocol-source-review.md) and
[schema-manifest.md](schema-manifest.md). Older task handoffs and their full RED/pass
evidence remain in Git history (`git log -p -- docs/implementation-status.md`).

## Current checkpoint

| Field | Value |
| --- | --- |
| Overall state | **WAITING** — MD v2, OE v25 (from official testnet v25 XML), opt-in liquidation notifications (`PositionMoved`), and `SEQUENCE_RESET` reconnect complete; waiting on `2026-12-15` prod v25 XML hash re-verification, private-environment inputs (`VAL-EC2`), or an in-scope consumer repo (`CON-01`) |
| Identity gate | Not paused: `SPEC-01` resolved 2026-08-27 by formal Deribit clarification (see source review) |
| Active task | None |
| Blocking | Production OE v25 XML hash re-verification awaits `2026-12-15` promotion; `VAL-EC2` needs assigned private-network environment and credentials; no consumer repository is in scope |
| Last completed | `SPEC-09`, `OET-08`, `ORD-08`, `SPEC-08`, `SPEC-07` (2026-12-14); `RST-08`, `MDA-06`, `MDA-05` (2026-10-28); `SPEC-06` (2026-10-27) |
| Last source audit | Full audit 2026-12-14: MD moved to v2 (prod & testnet); OE moved to v23 (prod) and v25 (testnet, prod scheduled 2026-12-15; testnet v25 XML pinned locally pending prod hash confirmation) |
| Local verification | 2026-12-14: 414/414 passing across all 70 test classes (376/376 clean non-socket suite + 38/38 loopback-socket suite), no failures/errors/skips |
| Production readiness | **No** — production v25 XML confirmation (`2026-12-15`), consumer integration, joint builds, private connectivity/authentication validation, and operations/rollback validation remain |
| Exact next action | Re-download production `deribit-sbe-order-api.xml` once v25 promotes on `2026-12-15` and verify its SHA-256 matches the pinned testnet v25 XML (`4564E8D2...`); or activate `VAL-EC2` once private-network inputs are assigned. |

## Open questions and known gaps

1. **REST authentication conflict.** The authentication guide requires HTTP Basic on every
   request; the OpenAPI specifies Bearer on private endpoints and none on public
   instruments. The existing OpenAPI-shaped behavior stays isolated pending formal
   clarification or private live evidence.
2. **Combo synthetic-leg `Trade` (31).** The trades reference does not say which instrument
   ID a combo leg carries. `TradeSummaryContext` requires each `Trade` to match its
   summary's instrument and fails closed otherwise, so leg IDs would fail the feed. Needs a
   Deribit clarification or live evidence, not a guess.
3. **REST `order_state = "speed_bumped"` vs OpenAPI.** `speed-bumps.md` notes a speed-bumped
   order may temporarily appear with `order_state = "speed_bumped"` on open-order queries,
   while the OpenAPI still enumerates only `"open"`. Kept conservative pending live evidence.
4. **Unvalidated live behavior.** v19+ `NewOrderResponse.flags` echo; MD v2 delayed
   `BlockTrade` prints; v22 `liquidationNotifications` / `PositionMoved`; v24 multi-part
   `OrderFillsContinued`; v25 `OrdersCanceled` cancel source (plus prod v25 XML confirmation
   on `2026-12-15`); weekly `SEQUENCE_RESET` reconnect; trade and block-trade framing; MD
   templates 12/14/15/33 (absent from the official PCAP); both redundant public lifecycles
   against a private environment.
5. **Intermittent allocation probes.** `FeedSequenceTrackerTest` and
   `StarbaseMarketDataAssemblyTest` occasionally report 56–528 bytes after warm-up on the
   reference workstation, also on an unmodified pre-`SPEC-06` checkout. No recent change
   caused it; it is tracked under `VAL-01`–`VAL-07`.
6. Index definition/info identities reach the primitive reference channel, but there is no
   named index registry.
7. No consumer dependency, backend selection, stream/execution/health adapter, joint build,
   deployment configuration, or rollback validation exists.

## Most recent completed work

Behavior is specified in the contract and source review; only the essentials and evidence
are kept here.

### `SPEC-09` order-entry schema v24–v25 (2026-12-14)

Pinned official testnet OE schema `2101` v25 (`4564E8D2...`, scheduled for production
promotion `2026-12-15`; must be re-verified byte-for-byte against the production XML URL
once promoted), raised dispatch/negotiation/`LogonConf` echo and `StarbaseTestEnvironmentMain`
to v25, and recognized `OrderFillsContinued` (316) and `MassQuoteFillsContinued` (318, floor
24, unimplemented mass quote fails closed). Added v24 `messageFlags.isLastMessage` (bit 0,
reserved bits rejected) to `NewOrderResponseDecoder` (root 96 → 97 bytes),
`AmendOrderResponseDecoder` (93 → 94 bytes), and `OrderPlacedDecoder` (88 → 89 bytes),
preserving all legacy pre-v24 layouts. Added hardcoded zero-allocation
`OrderFillsContinuedDecoder` (template 316, 49-byte root block + fills/legs groups) and
routed it in `OrderEntryMessageDispatcher` (all 27 layouts). Added v25 optional
`cancelCorrelationId` (offset 17, null `Long.MIN_VALUE`) and `cancelApiKeyId` (offset 25,
null `Integer.MIN_VALUE`) to `OrdersCanceledDecoder` (root 17 → 29 bytes). Implemented the
zero-allocation per-session multi-part fill continuation state machine in
`StarbaseOrderEntryApi` across `NewOrderResponse`, `AmendOrderResponse`, `OrderPlaced`, and
`OrderFillsContinued`: holds status finalization, correlation completion, and `orderEvents`
until `isLastMessage = 1` matches the exact cumulative fill total, clears state on
disconnect/close, and fails closed on orphan, empty, mismatched, interleaved, or
inconsistent continuations.
Evidence: compile RED across 5 test files, behavioral RED (`1/99`,
`StarbaseOrderEntryAssemblyTest#testVersionTwentyFourMultiPartNewOrderAmendAndOrderPlacedContinuationsReconcileExactFills`),
focused 99/99 pass, full 414/414 pass across all 70 test classes (376/376 clean non-socket +
38/38 loopback-socket) including post-warm-up zero-allocation assertions on all new/updated
decoders.

### `OET-08` weekly `SEQUENCE_RESET` reconnect handling (2026-12-14)

Added zero-allocation `LoggedOutCodec.isSequenceResetReason(buffer, offset)` matching exact
ASCII `"SEQUENCE_RESET"`. Handled `LoggedOut` (template 5) in `AuthenticationStateMachine`
(failing as `FAILURE_REJECTED` with `isSequenceResetRequired()`) and in
`StarbaseOrderEntryApi.Session` both pre-auth (bypassing stale prior-session sequence checks
when a reset gateway sends `seq=1`/`ack=0`) and post-auth. On `"SEQUENCE_RESET"`, only the
affected side resets its `SessionSequenceState` to `(1, 1)` and sends `resetSeqNum=1` on
reconnect, clearing the reset flag only upon `LogonConf` and clearing only that session's
per-order event-sequence watermarks in `LocalOrderStateStore.resetSessionEventSequences` so
surviving GTC orders can be amended/canceled cleanly post-reset while the peer session's
sequence domain stays intact. Ordinary `LoggedOut` reasons continue prior sequences with
`resetSeqNum=0`; all disconnect, peer-recovery, and REST reconciliation readiness gates remain
enforced.
Evidence: compile RED (8 errors across 3 test files), focused 51/51 pass (including
post-warm-up zero-allocation check on `LoggedOutCodec.isSequenceResetReason`), full 405/405
pass across all 70 test classes (367/367 clean non-socket + 38/38 loopback-socket).

### `ORD-08` opt-in liquidation notifications & `PositionMoved` (2026-12-14)

Added hardcoded zero-allocation `PositionMovedDecoder` (template 330, 52-byte body,
`messageLength=84`, aligned `88`, version floor 22) and routed it in
`OrderEntryMessageDispatcher` (all 26 layouts). Added opt-in `liquidationNotifications`
to `StarbaseOrderEntryContext` (default `false`, must match across A/B pairs) and
`AuthenticationStateMachine`, plus stable zero-allocation channels
`getPositionMovesChannel()` (`StarbasePositionMoveChannel`) and
`getLiquidationFillsChannel()` (`StarbaseLiquidationFillChannel`) backed by bounded O(1)
primitive `matchId` deduplication (`LiquidationNotificationTracker`). Non-opted-in sessions
fail closed on `PositionMoved` or `FillFlags.isLiquidation`; opted-in sessions deduplicate
A/B copies, handle mixed client/liquidation `OrderFilled` messages without mutating
`LocalOrderStateStore` for liquidation orders, and fail closed on contradictory duplicates
or local-order ID collisions.
Evidence: compile RED across 6 test files, focused 56/56 pass, non-socket OE regression
195/195 pass including post-warm-up zero-allocation checks for decoder, tracker, and
channels.

### `SPEC-08` order-entry schema v20–v23 (2026-12-14)

Pinned production OE schema `2101` v23 (`757731EA...`), raised the dispatch ceiling and
negotiation/`LogonConf` echo to v23, and updated `LogonEncoder`/`LogonDecoder` for the v22
69-byte body appending `liquidationNotifications` (rejecting opt-in below `schemaVersion` 22
while retaining 68-byte legacy v13–v21 decoding). Accepted `SessionRejectReason` 1–7
(`MESSAGE_NOT_PERMITTED`), `OrderRejectReason` 0–34 (`PORTFOLIO_INSTRUMENT_NOT_ALLOWED`,
`MMP_REQUIRED`, `SPEED_BUMPED`), and `OrderFilled` `FillFlags.isLiquidation` (XML bit 2 /
`0x04` at header v22–v23 only). Recognized `PositionMoved` (330, floor v22) in
`OrderEntryTemplateDispatch`, verified `SPEED_BUMPED` (34) amend rejects preserve queued
order state, failed closed on unrequested liquidation fills, and updated
`StarbaseTestEnvironmentMain` to v23.
Evidence: compile RED (13 errors), `CancelOrderCodecsTest` ceiling update (`20 -> 24`),
affected OE/connection/assembly suites 117/117 pass including post-warm-up zero-allocation
checks.

### `SPEC-07` market-data schema v2 (2026-12-14)

Pinned MD schema `2102` v2 (`AC5FBE5B...`), expanded `MarketDataTemplateDispatch` to header
versions 0–2, and updated `BlockTradeDecoder` for v2's 88-byte body (`messageLength=104`,
ignored `padding2` at offset 78, optional `executionTimestamp` at offset 80, and
`TradeFlags.wasDelayed` at XML bit 2 / `0x04`). Delayed/timestamp consistency is enforced
on v2 `BlockTrade` while `TradeSummary`, `Trade`, and v0/v1 `BlockTrade` continue to reject
`wasDelayed`. `StarbaseBlockTradeListener` / `StarbaseBlockTradeChannel` /
`BlockTradeContext` now forward `executionTimestampNanos` (`Long.MIN_VALUE` when not delayed
or below v2) without allocation.
Evidence: compile RED (26 errors across updated tests), `RetransmitCodecsTest` version-stamp
update (`1 -> 2`), affected MD suites 67/67 pass (including PCAP replay and zero-allocation
checks).

### `RST-08` structured REST `Retry-After` (2026-10-28)

`StarbaseRestException.retryAfterSeconds()` returns the RFC 9110 delay-seconds header of
every failure built from an HTTP response. `NO_RETRY_AFTER` (-1) covers an absent,
HTTP-date, signed, fractional, empty, or over-18-digit header, plus timeouts and I/O
failures. Nothing is retried or throttled automatically; the recovery cache keeps its
one-minute minimum.
Evidence: compile RED (10 errors), behavioral RED (1/6, `expected <37> but was <-1>`),
affected REST suites 40/40, parser mutation check, clean 384/384. No live request.

### `MDA-06` trade-summary recovery reset (2026-10-28)

`TradeSummaryContext.reset()` runs at startup and on every `requireFreshSnapshot`,
alongside the block-trade reset. A reset context joins: trades without an observed summary
are skipped until the next `TradeSummary`. Once aligned, nested summaries, orphan trades,
instrument mismatches, and `EndOfCycle` before all trades fail closed. The failure flag
still blocks the replay and legacy paths until the next reset.
Evidence: RED 3/15 intended failures, affected 37/37, three mutation checks, clean 382/382.

### `MDA-05` market-data block trades (2026-10-28)

`BlockTradeDecoder` (layout in the schema manifest) feeds the stable
`getBlockTradesChannel(instrumentId)` channel with every field plus the fill's index and
last-fill marker. `BlockTradeContext` frames every block trade by the header transaction
flags, joins after a reset, and fails orphan, nested, or cross-instrument fills closed once
aligned. Every pinned MD template now has a codec, so a datagram carrying any out-of-schema
template ID (all counted headers are checked) increments `unknownTemplates` and closes
assembly readiness until restart.
Evidence: RED (retargeted fatal test; 69 compile errors), affected 48/48, three mutation
checks, clean 379/379. A same-day revalidation found the XMLs, OpenAPI, binary reference,
changelog, trades, and book-maintenance pages unchanged since 2026-10-27.

### `SPEC-06` order-entry schema v19 (2026-10-27)

The OE pin, negotiation, `LogonConf` echo, and non-trading runner use v19; header stamps
above 19 fail closed. Reject reasons 0–31 (`CANCEL_ONLY`) are accepted. `NewOrderResponse`
uses the 94-byte root block below header v19 and 96 bytes at v19. `LocalOrderStateStore`
retains each order's submitted uint16 wire flags (`UNKNOWN_ORDER_FLAGS` for legacy
registration). A mismatched v19 echo fails the session closed before placement.
Evidence: compile RED (18 errors), behavioral RED 31/81, affected 132/132 across 17
classes, two mutation checks, clean 370/370, second full source download byte-identical.
Live echo behavior awaits `VAL-EC2`.

## Completed task inventory

Tests and source are the detailed record; the schema manifest is the byte-layout inventory.

| Completed IDs | Implemented behavior | Main proof |
| --- | --- | --- |
| `FND-01`–`FND-06` | Maven artifact; pinned sources/resources; byte fixtures; validated contexts, wipeable credentials, factory, explicit lifecycle, stable primitive channels | `ArtifactBaselineTest`, `ProtocolSchemasTest`, `WireTestSupportTest`, `ConfigurationTest`, `FactoryLifecycleTest`, `StarbaseLongChannelTest` |
| `COD-01`–`COD-06` | Bounds/unsigned/alignment primitives; TCP, UDP, and MD headers; exact Price9/Decimal72; schema/template/version dispatch | `codec/common/*Test.java` |
| `MDC-01`–`MDC-07` | Hardcoded MD reference, L3, trade, snapshot/cycle, and retransmit layouts; UDP packet validation; official PCAP replay | `codec/marketdata/*Test.java`, checked-in PCAP and golden trace |
| `MDT-01`–`MDT-06` | UDP receiver; feed sequencing/heartbeats; A/B arbitration; retransmit transport; snapshot synchronization; health counters | `marketdata/*Test.java` |
| `BOK-01`–`BOK-07` | Exact 64-bit instrument registry; fixed-capacity L3 store and mutations; level aggregation/priority; coherent, double-buffered publication | `book/*Test.java` |
| `MDA-01`–`MDA-06` | Channel caches; reference, book, trade, and block-trade channels; PCAP-to-channel replay; trade/block-trade context reset and join | `MarketDataChannelRoutingTest`, `OrderBookChannelTest`, `TradesChannelTest`, `BlockTradesChannelTest`, `PcapToChannelsReplayTest`, `StarbaseMarketDataAssemblyTest` |
| `OEC-01`–`OEC-06` | 27 hardcoded order-entry layouts (including `OrderFillsContinued` 316 and `PositionMoved` 330) with fail-closed dispatch | `codec/orderentry/*Test.java` |
| `OET-01`–`OET-08` | TCP frame assembly and partial writes; connection loop; authentication; heartbeat; sequence/resend; reconnect/readiness gates; weekly `SEQUENCE_RESET` per-side reconnect | `orderentry/connection/*Test.java`, `StarbaseOrderEntryAssemblyTest` |
| `ORD-01`–`ORD-08`, `CLIENT-ID-01` | Correlation table; cross-session order state; command facade; exact-once fills; native and canonical String client IDs; one-send A/B routing; exact REST/SBE reconciliation; opt-in A/B deduplicated liquidation fills & `PositionMoved` channels | `orderentry/state/*Test.java`, `orderentry/command/*Test.java`, `OrderStateReconciliationTest`, `LiquidationNotificationTrackerTest`, `StarbaseOrderEntryAssemblyTest` |
| `RST-01`–`RST-08` | REST transport; instruments and filters; open-order metadata and flags; cancel-all/lock/unlock; recovery cache; `Retry-After` | `rest/*Test.java` |
| `SPEC-01`–`SPEC-09` | Identity clarification; current schema/REST adoption through MD v2 and OE v25 (v24 multi-part fills, v25 cancel source) with per-message version compatibility | `ProtocolSchemasTest`, `TemplateDispatchTest`, codec and assembly tests, `StarbaseTestEnvironmentMainTest` |
| `ASM-MD`, `ASM-OE` | Redundant public market-data and order-entry lifecycles with fail-closed recovery/readiness | `StarbaseMarketDataAssemblyTest`, `StarbaseOrderEntryAssemblyTest` |

Post-warm-up zero-allocation assertions cover every implemented normal path; list them with
`rg -n "[Aa]llocat(e|es|ion).*([Nn]othing|0 bytes)|0 allocated bytes" src/test/java`.
They do not replace the pending end-to-end benchmark.

## Remaining work

| ID | State | Work | Dependency |
| --- | --- | --- | --- |
| `VAL-EC2` | WAITING | Re-verify production OE v25 XML hash after `2026-12-15` promotion, then run the credential-safe non-trading validator and record private connectivity, REST/authentication, SBE A/B v25 negotiation, and available multicast evidence | Production v25 release (`2026-12-15`); assigned private-network configuration and credentials |
| `CON-01`–`CON-08` | TODO | Validate a representative consumer dependency, independent backend selection, lifecycle holder, book/trade adapters, execution/amend/cancel/open-order paths, and health/rollback | A consumer repository explicitly in scope; follow its own guidance |
| `VAL-01`–`VAL-07` | TODO | Artifact and consumer-graph builds; replay/recovery/TCP scenarios; end-to-end allocations (including the intermittent probes); private smoke tests including live v19+ flag echo, v22 opt-in liquidation notifications, v24–v25 multi-part fills/cancel source, and weekly `SEQUENCE_RESET` reconnect; operations/configuration/rollback audit | All integration work |

Never bypass `ORD-07` reconciliation or any assembled readiness gate during integration.

## Exact restart procedure

1. Run `git status --short` here and in any explicitly scoped dependency/consumer
   repository; preserve user and unrelated changes. Inspect branch/remotes directly.
2. Read the contract, this file, the source review, and the schema manifest.
3. Download every source in both tables of
   [protocol-source-review.md](protocol-source-review.md) and compare SHA-256 values. If
   anything changed, update the audit and re-scope test-first before protocol or runner
   changes.
4. Preserve all completed behavior. Do not guess through the REST authentication conflict or
   bypass any reference, reconciliation, sequence, book, or session readiness gate.
5. Once OE v25 promotes to production (`2026-12-15`), re-download production
   `deribit-sbe-order-api.xml` and confirm its SHA-256 matches the pinned testnet v25 XML
   (`4564E8D2...`). If any bytes differ, update the audit and re-scope test-first before
   live validation.
6. With private access, record `VAL-EC2` active, then run the test-scope runner
   `io.contek.invoker.deribit.starbase.live.StarbaseTestEnvironmentMain` (`--help` lists
   its settings) from the private-network instance with state changes disabled. Collect its
   complete `STARBASE_TEST` output; never record secrets or private endpoints.
7. Activate `CON-01` only when a representative consumer repository is explicitly in scope:
   read its guidance and git status, record `CON-01` active, add the smallest dependency and
   backend-selection RED tests, then proceed one row at a time.

## Local verification

```text
Windows:      .\mvnw.cmd clean test
Linux/macOS:  ./mvnw clean test
Focused:      ./mvnw -B -ntp "-Dtest=StarbaseRestTransportTest,OpenOrderRecoveryCacheTest" test
Runner help:  java -cp target/test-classes:target/classes io.contek.invoker.deribit.starbase.live.StarbaseTestEnvironmentMain --help
```

The runner's `--help` output is not live validation.
