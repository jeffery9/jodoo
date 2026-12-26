# Declarative Webhooks (R41)

R41 adds record-driven webhook endpoints on top of the R33 message channels. No new event bus, network client library or callback interpreter is introduced: outbound delivery goes through `MessageService.send` / `HttpGatewayChannel`, inbound requests are normalized by `HttpGatewayChannel.ingestWebhook` and routed by `MessageService.ingest`, and event fan-out reuses the existing ORM automation and bus notification hook SPIs. This document describes the implemented slices; the remaining acceptance items are listed in `docs/ROADMAP.md` §R41.

## 1. Records and composition

`src/jodoo/core/message/WebhookDefs.java` declares two ordinary `Env`-backed models, opt-in through `WebhookDefs.defs()` in the `RegistryPresets` composition root:

| Model | Fields |
| :--- | :--- |
| `webhook.endpoint` | `name`, `url`, `secret` (`mask("full")`), `event`, `model_name`, `scope`, `signature_id`, `active` (default `false`), `max_attempts` (default 3), `backoff_millis` (default 0) |
| `webhook.delivery` | `endpoint_id`, `event`, `status`, `attempt`, `response_code`, `idempotency_key`, `signature_id`, `timestamp` |

`WebhookService` keeps the in-process `HttpGatewayChannel` registry (channel id `webhook.<record id>`), the signing secrets and the bounded inbound nonce window. Endpoints are disabled by default; every business write uses the caller's `Env` so `AclService`, field masking and record rules apply unchanged (invariant 22), with no implicit `sudo()`.

## 2. Registration and SSRF allowlist

`WebhookService.register(env, vals)` validates the declaration before creating a record: `name`, `event`, `model_name`, `scope` and `signature_id` are restricted to `[A-Za-z0-9_.:-]{1,64}`, the secret is non-blank and bounded to 256 characters, and `max_attempts` / `backoff_millis` are range-checked. `validateEndpoint` accepts only `http://` / `https://` URIs whose host is in the loopback allowlist (`127.0.0.1`, `localhost`, `::1`), and rejects user info, query strings and fragments. This prevents metadata-service SSRF and credential leakage through URLs at registration time.

`describe()` exposes only credential-free channel descriptors (`id`, `kind`, `healthy`, endpoint without query). The `secret` field declares `.protect("encrypt", "webhook.secret")` plus `.mask("full")`: compositions register the key through `MaskingService.setKey`, `Env.write` stores a versioned AES-GCM envelope, `Env.readRaw` decrypts it for internal rotation, and an ordinary restricted read returns `******`. Secrets appear in no descriptor, receipt or `webhook.delivery` row.

`deactivate(env, id)` writes `active=false` and unregisters the channel, so it no longer receives fan-out.

## 3. Event fan-out and delivery audit

`fire(env, event, model, subject, body, idempotencyKey)` rejects forged identifiers and blank/oversized idempotency keys, then iterates active endpoint rows matching the event and optional `model_name` filter. For each channel it builds an outbound `MessageEnvelope` and calls `messages.send(env, envelope, List.of(channelId))`, so each endpoint gets an independent `DeliveryReceipt` and a failure in one channel does not suppress the others. One `webhook.delivery` audit row per receipt records status, response code, idempotency key, optional signature id and timestamp.

`fire` reads `max_attempts` (1..5, default 3) and `backoff_millis` (0..1000, default 0) from each endpoint row and retries only that endpoint's `messages.send` call while its receipt is not `SENT`, sleeping `backoff_millis × attempt` between attempts. The receipt returned to the caller is the final one per endpoint, but every attempt writes its own `webhook.delivery` row carrying the attempt number, so a failing endpoint cannot suppress another endpoint's fan-out and the retry budget cannot be raised through hostile declarations. `Neutralization.assertEgressAllowed(env, "message.webhook")` runs before the first attempt.

`HttpGatewayChannel.send` applies the R34 `Neutralization.assertEgressAllowed` / `assertEgressAllowedConfig` gates before opening any socket, signs the JSON payload with HMAC-SHA256 in `X-Jodoo-Signature`, and forwards any `X-Jodoo-Signature-Id` header. Outbound bodies are bounded by `MessageEnvelope.MAX_BODY_BYTES = 64 KiB`; inbound webhook bodies are bounded by `HttpGatewayChannel.MAX_WEBHOOK_BYTES = 64 KiB`.

## 4. Inbound replay window

`ingestWebhook(env, messages, rawBody, signature)` gained a `signedPrefix` overload so the R41 signature covers `timestamp.nonce.` + `rawBody` instead of the bare body. Verification uses `MessageDigest.isEqual` (constant time), the body must be a bounded JSON object, and normalization produces an inbound `MessageEnvelope` routed through `MessageService.ingest`.

`WebhookService.ingest(env, endpointId, rawBody, signature, timestampSeconds, nonce)` adds:

1. `Neutralization.assertInboundAllowed(env, "message.webhook")` before any parsing or routing.
2. A 300-second timestamp window and a `[A-Za-z0-9_.:-]{1,64}` nonce that must equal the body's `idempotency_key`.
3. A bounded `LinkedHashSet` of at most 4096 `channel:timestamp:nonce` keys; replays and stale timestamps are rejected. A nonce is recorded only after signature verification succeeds, so a forged request cannot consume it.

## 5. HTTP ingress

`http.WebhookIngestor` is a functional SPI so `http` does not import `message`: `JodooServer.withWebhookIngestor` attaches an opt-in composer and `serve` routes `POST /webhook/<endpointId>` through it. The route returns 404 until an ingestor is attached, accepts only a 1–9 digit id, `X-Jodoo-Timestamp` (bounded decimal), `X-Jodoo-Nonce` (`[A-Za-z0-9_.:-]{1,64}`) and the `X-Jodoo-Signature` header, and maps ingest failures to bounded JSON 400 responses, R34 neutralization to 403, and non-POST methods to 405. When `server.apiTokensEnabled` is set, the route requires a valid R42 bearer token through `RpcServer.authenticatedUid(null, authorization, "/webhook")` (hence the `rpc` scope, R34 gate and `TokenRateLimiter`), returning 401 before the ingestor; R34 neutralization is checked first and returns 403. The `authorization` header is passed to the composed ingestor. The composed ingestor calls `WebhookService.ingest`, so the replay window, constant-time verification, `MessageService` routing and R34 gates are the same as the programmatic path.

## 6. Event sources and host composition

`message.WebhookEventSource` implements the existing `meta.AutomationHook` SPI and decorates `meta.BusNotificationHook`, so the ORM keeps no dependency on `message` and no new event bus is introduced. Installing it as `RegistryManager.automationHook` turns `on_create` / `on_write` / `on_unlink` into `orm.on_create` / `orm.on_write` / `orm.on_unlink` webhook events; an optional delegate (`AutomationService::run`) keeps the `base.automation` and server-action chain in place. `busHook(bus)` wraps `BusService.onWrite` and additionally emits `bus.notification`, while `onChatterMessage` passes through unchanged so chatter bodies never enter a webhook payload.

Every payload is bounded JSON carrying only `event`, `model`, at most 100 positive ids and at most 64 sorted changed field names. A monotonic sequence plus timestamp forms the idempotency key, so `MessageService`'s per-channel dedupe never collapses two distinct writes. The source skips internal models (`webhook.endpoint`, `webhook.delivery`, `bus.bus`, `ir.message.delivery`), caps reentry at depth 3, and honours `skip_automation` / `skip_webhook_events`. Neutralization rejections and ACL denials are swallowed for the fan-out only: the business write that produced the event still succeeds, without any `sudo()`.

`WebhookService.restore(env)` is the composition-root entry point for persisted records: it scans active `webhook.endpoint` rows, re-applies the SSRF allowlist and identifier bounds to hostile persisted values, decrypts `secret` through `Env.readRaw` (R35), and rebuilds the signed `HttpGatewayChannel` registry. A restarted host or a newly composed database view therefore needs no hard-coded channel registration; calling `restore` twice is idempotent. The masking key must be registered by the composition root before persisted secrets are decrypted.

`host.WebhookComposition` is the real host's composition root behind the strict `server.webhooksEnabled` key (default `false`, 53-key schema). It takes the R35 key material from `JODOO_WEBHOOK_SECRET_KEY` (a startup secret outside the strict key schema, bounded to 256 characters, failing closed when absent), registers it only when no key is active, installs the `webhook.*` models on the registry manager, calls `restore`, installs `WebhookEventSource` composed with the existing `AutomationService::run` hook and wraps an already installed bus hook. `JodooServerMain` attaches the returned `WebhookIngestor` to the HTTP role and composes the same event sources on each `DatabaseManager` holder's isolated runtime. `JodooServer` keeps the `/webhook/<id>` route at 404 unless `config.webhooksEnabled()` is set, so attaching an ingestor alone cannot open ingress.

## 7. Known boundaries

- The endpoint URL allowlist is loopback-only. Redirect/private-network egress checks for remote hosts are not implemented, and the masking key must be registered by the composition root before endpoints are created.
- The HTTP route needs a composed `WebhookIngestor` plus `server.webhooksEnabled=true`; `/webhook/<id>` is served by the root composition and does not dispatch to a database view, so per-database holders get ORM/bus outbound fan-out but not their own ingress route.
- Signing secrets live in the service's in-process map plus the masked `webhook.endpoint.secret` field; endpoint `scope` is an exact fan-out filter, not an R42 token scope.

## 8. Verification

`features/webhook.feature` defines 14 Gherkin scenarios in 1:1 correspondence with `test/jodoo/core/bdd/WebhookBddTest.java`, registered in `TestSuite.CLASSES`: allowlisted registration and secret-free descriptors, event fan-out with independent receipts and audit, inbound replay window and signature fail-closed (including nonce non-consumption), neutralization and hostile-input rejection, bounded retry/backoff with per-attempt audit, HTTP ingress signature/replay headers with token identity, secret rotation, config-source secret resolution, at-rest protection and scope bounds, caller-ACL enforcement, ORM-write fan-out through host-composed persisted endpoints (with the `base.automation` delegate and no recursion), bus-notification fan-out under neutralization / `skip_automation`, and the strict `server.webhooksEnabled` host composition with default-off HTTP ingress, restored channels, replay-window ingress and ORM fan-out. Tests use loopback `HttpServer` receivers only; full gate: `./run-tests.sh` → **948 Java / 139 JS PASS**.
