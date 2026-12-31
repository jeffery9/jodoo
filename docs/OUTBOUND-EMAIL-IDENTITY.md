# Outbound Email Identity Specification

**Status**: Design specification (no implementation yet)
**Scope**: Separating the displayed author identity (`From`), the on-behalf-of agent (`Sender`), the reply destination (`Reply-To`), and the SMTP envelope sender (`MAIL FROM`, which determines `Return-Path`) for outbound email sent through `SmtpEmailChannel`.
**Related documents**: `docs/EVENT-SYSTEM.md` (event delivery rules), `docs/AI-NATIVE-UI-UX.md` (Operation Execution Protocol), `docs/WEB-DESIGN-SYSTEM.md` (UI tokens), `src/jodoo/core/message/MessageEnvelope.java`, `src/jodoo/core/message/SmtpEmailChannel.java`, `src/jodoo/core/message/MailTransportRegistry.java`, `src/jodoo/core/ir/IrDefs.java`.

## 1. Problem and Normative Grounding

Today `SmtpEmailChannel` uses one `from` value for both the RFC 5322 `From:` header and the SMTP `MAIL FROM:<...>` envelope command. `MessageEnvelope.sender()` and `MessageEnvelope.metadata()` are ignored. The channel emits only `From`, `To`, `Subject`, `MIME-Version` and `Content-Type`; there is no `Reply-To`, no `Sender`, and no independent envelope sender.

Business cases that cannot be expressed today:

- A system mailbox sends on behalf of a department or a user, and replies should return to the department/user rather than the SMTP account.
- A shared SMTP relay sends notifications for several authorized domains, with explicit authorization preventing arbitrary identity spoofing.
- Bounce handling requires a dedicated `MAIL FROM` address distinct from the displayed `From`.

**Normative references**: RFC 5322 §3.6.2 (`From`, `Sender`, `Reply-To`), RFC 5321 §4.1.1.2 (`MAIL FROM` reverse-path), RFC 5322 §3.6.7 (`Return-Path`), RFC 7208 (SPF), RFC 6376 (DKIM), RFC 7489 (DMARC).

**Key SMTP rule**: `Return-Path:` is added by the **final receiving MTA** from the SMTP envelope `MAIL FROM` value. The originating client MUST NOT emit a `Return-Path:` header on the wire. Controlling `Return-Path` therefore means controlling `MAIL FROM`, not forging a header.

## 2. Identity Concepts

| Concept | Wire representation | Meaning | Default |
| :--- | :--- | :--- | :--- |
| Displayed author identity | `From:` header | Who the message appears to be from | `ir.mail_server.email_from` |
| On-behalf-of agent | `Sender:` header | Who actually transmitted it on behalf of the author | Absent unless `sender != from` or explicitly configured |
| Reply destination | `Reply-To:` header | Where replies are addressed | Absent; replies go to `From` |
| Bounce destination | SMTP `MAIL FROM:<addr>` (becomes `Return-Path:` on delivery) | Envelope sender for bounces and SPF check | `ir.mail_server.email_from` |
| SMTP authentication account | `smtp_user` / `smtp_pass` | Credential authenticating to the relay | `ir.mail_server.smtp_user` |

`From` and `MAIL FROM` are independent but must stay **domain-aligned** for deliverability: DMARC requires the `From` domain to align with either the SPF-authorized `MAIL FROM` domain or a DKIM `d=` domain. jodoo currently has no DKIM signing; therefore the default policy restricts `From` to domains explicitly authorized on the SMTP server (§4).

## 3. Configuration Model

### 3.1 `ir.mail_server` extensions (persistent server-level defaults)

Add to `IrDefs.mailServer()` without changing existing fields:

| Field | Type | Purpose |
| :--- | :--- | :--- |
| `reply_to` | char, optional | Default `Reply-To` address for this server |
| `envelope_from` | char, optional | Default SMTP `MAIL FROM`; defaults to `email_from` |
| `sender_header` | char, optional | Default `Sender:` header for on-behalf-of sends |
| `authorized_from_domains` | text, optional | Comma-separated domains allowed in `From:` for this server; empty means only `email_from`'s domain |
| `allow_envelope_from_override` | boolean, default `false` | Permits per-message `envelope_from` different from `email_from` within authorized domains |

`smtp_pass` stays `mask("full")`, read only through `Env.readRaw` in `MailTransportRegistry`, and never appears in `MessageService.describe()` or delivery logs.

### 3.2 Per-message override via `MessageEnvelope.metadata`

`MessageEnvelope` already carries `sender` and an immutable `metadata` map. No new Java record fields are required. Reserved metadata keys (all optional, all plain addr-spec strings):

| Key | Effect |
| :--- | :--- |
| `email_from` | Overrides the `From:` header |
| `email_sender` | Overrides the `Sender:` header |
| `email_reply_to` | Overrides the `Reply-To:` header |
| `email_envelope_from` | Overrides SMTP `MAIL FROM` (gated by `allow_envelope_from_override`) |
| `email_on_behalf_of_uid` | Optional provenance id of the delegating user for audit; never changes the SMTP account or grants authority by itself |

`MessageEnvelope.sender()` is mapped to `email_from` only when `email_from` metadata is absent and `sender` is a valid address; it MUST NOT silently become `MAIL FROM`.

**Precedence**: per-message metadata > `ir.mail_server` configured fields > `email_from` legacy default. `Reply-To` has no implicit default beyond `ir.mail_server.reply_to`.

## 4. Authorization Policy (Anti-Spoofing)

The goal is **controlled delegation, not arbitrary identity forgery**.

1. **Domain allowlist**: a requested `From` domain is accepted only if it equals `email_from`'s domain or appears in `authorized_from_domains`. Wildcards, subdomain implied matches and unverified domains are rejected.
2. **Envelope sender restriction**: `MAIL FROM` defaults to `email_from`. A different `envelope_from` is accepted only when `allow_envelope_from_override = true` and its domain equals `email_from`'s domain or is listed in `authorized_from_domains`.
3. **Sender header restriction**: when `Sender:` differs from `From:`, the `Sender` address must be the server's `email_from` (or `sender_header` if configured) so the on-behalf-of agent is the authenticated relay identity.
4. **DMARC alignment check**: when `From` domain differs from `MAIL FROM` domain, delivery is allowed only if the administrator explicitly listed that `From` domain in `authorized_from_domains`, acknowledging that without DKIM signing DMARC alignment may fail at external receivers. The rejection/allow decision is logged.
5. **Caller authority**: only callers with write access to `ir.mail_server` (or a dedicated `mail.identity.delegate` grant) may supply `email_from`, `email_sender`, `email_reply_to` or `email_envelope_from` metadata. An unprivileged caller supplying those keys is denied with a plain `AccessError` and a `failed` `DeliveryReceipt`; the keys are stripped, never honored.
6. **No uid impersonation**: `email_on_behalf_of_uid` is audit provenance only. It does not elevate privileges and does not change `env.uid`.

## 5. SMTP Wire Contract

```text
MAIL FROM:<envelope_from>        (determines Return-Path at final MTA)
RCPT TO:<recipient>...
DATA
From: <resolved_from>
Sender: <resolved_sender>        (only when different from From)
Reply-To: <resolved_reply_to>    (only when configured)
To: <recipients>
Subject: <sanitized_subject>
MIME-Version: 1.0
Content-Type: text/plain; charset=utf-8

<body with dot-stuffing>
.
```

**Emission rules**

- `From:`, `To:`, `Subject:` always emitted as today.
- `Sender:` emitted **only** when the on-behalf-of identity differs from `From`, or explicitly configured. `From` stays a single addr-spec (RFC 5322 does not require `Sender` for a single author, but it is the standard mechanism for displaying "on behalf of").
- `Reply-To:` emitted **only** when present; never synthesized from `sender` or `smtp_user`.
- `Return-Path:` header **never** emitted by `SmtpEmailChannel`; it is set by the final receiving MTA from `MAIL FROM`.
- `MAIL FROM:<envelope_from>` replaces the current `MAIL FROM:<from>`; both header and envelope command must use the validated, authorized values.
- `Bcc`, `Cc`, attachments, HTML bodies and SMTPUTF8 remain out of scope.

## 6. Validation and Header Injection Defense

- Strict addr-spec validation: `local@domain.tld`, no CR, LF, NUL, `<`, `>`, whitespace, quotes, comments or display names; max 512 chars per address. Reuse and tighten the existing `ADDRESS` pattern in `SmtpEmailChannel`.
- Subject continues through `sanitizeLine`; body continues through CRLF normalization and dot-stuffing.
- Every configured or overridden address is validated before any socket is opened; an invalid address produces an `IllegalArgumentException` and a `failed` `DeliveryReceipt` without egress.
- All authorization checks run before `MAIL FROM`; a denied identity never reaches the wire.

## 7. Security, Audit and Failure Boundaries

- `Neutralization.assertEgressAllowed(env, "message.email")` and `assertEgressAllowedConfig("message.email")` remain the mandatory egress gates; `TLS` requirement for AUTH PLAIN is unchanged.
- Credentials stay read-masked (`Env.readRaw`) and are never written to `ir.message.delivery`, `event.log`, `describe()` or error details.
- `ir.message.delivery` and `event.log` record the effective `from`, `sender`, `reply_to`, `envelope_from` and `channel_id` for every send so "who sent on behalf of whom" is auditable.
- `MessageService.send` idempotency by `(channel, idempotencyKey)` is unchanged; the idempotency key must include the resolved identity tuple so changing `From` or `Reply-To` produces a distinct logical message.
- Denial or invalid identity fails that channel only, with a plain reason in the receipt; other channels and the caller's business transaction are unaffected.

## 8. Integration with Event Rules

`docs/EVENT-SYSTEM.md` defines `event.rule.channels` as allowlisted `MessageService` channel ids and `event.rule` templates as plain text. Outbound email identity composes as follows:

- `event.rule` gains optional `email_reply_to`, `email_from`, `email_sender` and `email_envelope_from` fields, consuming the same authorization policy as §4.
- `event.EventPreviewPanel` dry-run shows the resolved identity tuple (`From`, `Sender`, `Reply-To`, `Mail From`) so an administrator can verify delegation before enabling a rule.
- `event.log` stores the effective identity tuple alongside `channel_id`, `envelope_id` and `approval_state`.
- When `agent_mode = decide` (AI-assisted orchestration), the agent **never** supplies identity fields; identity comes only from the rule's declared configuration and human approval.

## 9. Web Client Configuration

- `ir.mail_server` form/list gains `reply_to`, `envelope_from`, `sender_header`, `authorized_from_domains`, `allow_envelope_from_override`, grouped under an "Outbound Identity" section using `docs/WEB-DESIGN-SYSTEM.md` tokens and plain text labels for validation states.
- `event.rule` form gains an "Outbound Identity" section in `event.EventDeliverySection`, rendered only when an email channel is selected.
- No new top-level menu or application; configuration stays inside the existing mail server and event rule forms.

## 10. Verification and Phases

| Phase | Deliverables | Gate |
| :--- | :--- | :--- |
| **P1 — Wire contract** | `ir.mail_server` identity fields, `SmtpEmailChannel` resolved identity tuple, `MAIL FROM` / `From` / `Sender` / `Reply-To` emission, authorization checks, no `Return-Path:` header | `features/outbound_email_identity.feature` + Java BDD with scripted SMTP wire capture: default parity, `Reply-To`, on-behalf-of `Sender`, distinct `MAIL FROM`, invalid/header-injection address, unauthorized domain rejection, unprivileged metadata denial, no `Return-Path:` header; `./run-tests.sh` green |
| **P2 — Event rule integration** | `event.rule` identity fields, dry-run preview, `event.log` identity audit | Gherkin/BDD for rule-configured identity, agent cannot override identity, receipt audit; `./run-tests.sh` green |
| **P3 — Web Client** | `ir.mail_server` and `event.rule` form fields, composed sections, light/dark screenshots | JS tests for field visibility and escaping, browser screenshots, full suite green |

All tests use a scripted SMTP endpoint with no external network call. Every phase ships Gherkin scenarios, TDD red→green→refactor tests in the area's existing test files, an English Conventional Commit, and `./run-tests.sh` PASS.

## 11. Open Decisions to Confirm

1. **Unauthorized identity behaviour**: hard rejection (recommended) versus fallback to `email_from` with a warning receipt.
2. **Default `Sender:` emission**: omit unless `From` differs from `MAIL FROM` (recommended) versus always emit `Sender: <email_from>` for explicit auditability.
3. **Domain allowlist granularity**: exact domain matching only (recommended for SPF/DMARC safety) versus explicit `*.example.com` suffix entries.
4. **Identity override authority**: reuse `ir.mail_server` write access (simplest) versus a dedicated `mail.identity.delegate` group for per-rule delegation.
