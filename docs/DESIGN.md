# Smart SMS — Design Document

Status: design agreed 2026-12-01. Implementation order and tasks: [`PLAN.md`](../PLAN.md).

Smart SMS is a fork of **Fossify Messages** (GPL-3.0, Kotlin) for one user's Samsung phone (sideloaded,
no Play Store). It adds two systems Samsung Messages and Google Messages lack:

1. **Spam filter in 3 layers**: sender → words/regex → bring-your-own AI. Each match **mutes** or **hides** a
   message, and never deletes it.
2. **Rule-based forwarding**: webhooks or phone numbers. Matching messages (receipts, package-tracking codes)
   reach an AI agent or automation. Sensitive messages (bank or service 2FA) can never be forwarded.

Both systems use the same rules, and both treat **alphanumeric senders** (text sender IDs such as `DHL`,
`IsraelPost` or `Bit`; the correct term is *alphanumeric sender ID*) exactly like phone numbers.

---

## 1. Requirements

### 1.1 User requirements (from the user)
| # | Requirement |
|---|---|
| R1 | Spam filtering in 3 layers: by sender (number / alphanumeric ID), by words/regex in the body, by AI judgement. |
| R2 | AI is bring-your-own provider (user's API key or self-hosted endpoint). No paid third-party service, no app backend. |
| R3 | Each rule sets an action: **Mute** (shown, silent) or **Block** (hidden, not deleted, restorable). |
| R4 | Forward SMS to **phone numbers** and **webhooks**, selected by rules: sender + regex. |
| R5 | Never forward everything. Sensitive 2FA must be impossible to forward, even when a forwarding rule is too broad. |
| R6 | Alphanumeric senders are first-class in every rule. |
| R7 | All baseline messaging features: threads, reply, search, notifications with direct reply, contacts, dual-SIM, MMS, archive, scheduled send. |
| R8 | Pure SMS/MMS. No RCS (Google Messages + carrier RCS dropped business SMS). |
| R9 | Dev setup like CallScribe: Windows, PowerShell, Gradle CLI, JDK 21, no Android Studio, phone over adb. |

### 1.2 Decisions taken
| # | Decision | Why |
|---|---|---|
| D1 | **Fork Fossify Messages** (not greenfield). | Mature SMS/MMS/dual-SIM/notification stack from day one. Our code lives in separate packages and touches upstream files only at a few hooks, so upstream fixes can still be merged. |
| D2 | **Shadow mode first.** | Phase 1 runs while Samsung Messages stays the default app. We receive `SMS_RECEIVED`, run the rules, do the forwarding and log what spam rules *would* do. There is zero risk to real SMS, and forwarding is usable in week one. |
| D3 | Rule engine, sanitizer and templates go in a **pure-Kotlin `:engine` module** (no Android imports). | Fast JVM unit tests and a small surface for the implementing agent. Fossify code stays untouched. |
| D4 | New screens in **Jetpack Compose** (Material 3) inside the Views-based Fossify app. | The same stack as CallScribe. Fossify's existing screens stay as they are. |
| D5 | AI providers: **OpenAI-compatible** (OpenAI, OpenRouter, Gemini's OpenAI endpoint, Ollama, LM Studio, vLLM) + **Anthropic** native. | Two implementations cover every provider. No native Gemini adapter. |
| D6 | Spam actions only ever change *our* metadata. **Nothing is removed from `content://sms`** by any rule. | Non-destructive (R3). Messages stay in OS backups and in other apps. |
| D7 | Fossify's built-in blockers (blocked numbers, blocked keywords, "block unknown") **drop the message before it is saved**. These blockers are removed from the receive path. Existing entries are imported as Block rules. | They violate D6. |
| D8 | App id `app.smsmanager` (debug: `app.smsmanager.debug`), display name "Smart SMS" (renamed from "SMS Manager" on 2026-12-10; ids, package and log tag kept). Fossify's Kotlin namespace `org.fossify.messages` is kept. | Avoids a mass rename, so upstream merges stay easy. |

### 1.3 Out of scope (v1)
RCS, cloud sync, AI-based *forwarding* decisions (forwarding is deterministic only), multi-user, Play Store,
iOS, end-to-end encryption.

---

## 2. Architecture

```
SMS_DELIVER (default app)          SMS_RECEIVED (shadow mode, not default)
        │                                     │
 Fossify SmsReceiver                  ShadowSmsReceiver  (no-op if we ARE default)
        │ 1. insertNewSMS → content://sms     │  (Samsung saves it)
        │    (always first, never skipped)    │
        └──────────────┬──────────────────────┘
                       ▼
             MessagePipeline.process(IncomingMessage, mode)
                       │
   ┌───────────────────┼────────────────────────────────────────────┐
   │ :engine (pure Kotlin)                                          │
   │  SenderNormalizer → SpamClassifier (L0 allow, L1 sender,       │
   │  L2 content) → [AiGate → Sanitizer → AiProvider (L3)]          │
   │  → ForwardPlanner (deny-list, rules, templates)                │
   └───────────────────┼────────────────────────────────────────────┘
                       ▼
   Room `smart.db`: verdicts, rules, targets, logs     WorkManager: ForwardWorker
                       ▼                                (webhook / SMS, retry)
   Notification: normal │ silent channel (mute) │ none (block)
   UI: inbox filter, Spam folder, rules, tester, logs
```

### 2.1 Receive path (default mode): order and failure rules
1. Fossify `SmsReceiver` reassembles the PDUs and **writes to `content://sms` first**. If anything after this
   throws, the message is still saved and still notified (fail-open: wrap the pipeline in `runCatching`, and on
   error fall back to the normal notification).
2. `MessagePipeline` runs layers 0–2 synchronously (<10 ms) and stores a `Verdict`.
3. If the AI gate passes, the L3 call runs **inline inside `goAsync()`**, with a hard **5 s** timeout on a
   background thread. The default SMS app gets a temporary network allowlist for SMS delivery, so this works
   in Doze. On timeout or error the verdict stays ALLOW (`reason = "AI unavailable"`) and the message is
   delivered normally.
4. The notification follows the final verdict.
5. The forwarding plan runs on the final verdict. Each delivery is enqueued as a `ForwardWorker` (expedited,
   `RUN_AS_NON_EXPEDITED_WORK_REQUEST` fallback, `CONNECTED` constraint for webhooks, exponential backoff, max 5
   attempts).

MMS: `MmsReceiver` gets the same hook after Fossify saves the MMS. The body is the text parts joined together,
and the sender is the MMS `from` address. Phase 4 covers it.

### 2.2 Shadow mode
- `ShadowSmsReceiver` is registered for `android.provider.Telephony.SMS_RECEIVED` (needs `RECEIVE_SMS`). It
  returns immediately when `Telephony.Sms.getDefaultSmsPackage(ctx) == packageName`, so a message is never
  processed twice.
- It runs the same pipeline with `mode = SHADOW`. Forwarding is **real**. Spam verdicts are stored and shown in
  the log, but nothing is hidden or muted (Samsung owns the notification).
- When the app is not default, the launcher opens **Smart SMS Home**: Rules, Tester, Forwarding log, Spam
  log, Settings, and a "Become default SMS app" button. It never opens Fossify's "make me default" flow on its
  own.

### 2.3 Module and package layout
```
sms-manager/                   (fork of FossifyOrg/Messages; remote "upstream" kept)
├─ engine/                     pure Kotlin/JVM library, package app.smsmanager.engine
│  ├─ model/      IncomingMessage, SenderKind, Rule, Condition, Action, Verdict, ForwardPlan
│  ├─ match/      SenderNormalizer, ConditionMatcher, RuleEvaluator
│  ├─ spam/       SpamClassifier (L0–L2), AiGate, OtpDetector
│  ├─ sanitize/   Sanitizer, UrlSanitizer
│  ├─ ai/         AiPrompt (builds the request text), AiVerdictParser (lenient JSON)
│  └─ forward/    ForwardPlanner, Template (placeholders + JSON escaping), LoopGuard, RateLimiter
├─ app/src/main/kotlin/org/fossify/messages/...   upstream code (minimal hooks only)
└─ smart/src/main/kotlin/app/smsmanager/           Android library, merged into the app
   ├─ data/       SmartDb (Room, separate file smart.db), DAOs, SettingsRepo, SecretStore
   ├─ pipeline/   MessagePipeline, ShadowSmsReceiver, ForwardWorker, ContactLookup, NotifyPolicy
   ├─ ai/         AiProvider, OpenAiCompatibleProvider, AnthropicProvider
   └─ ui/         Compose screens: Home, Rules, RuleEditor, Tester, SpamFolder, Logs, AiSettings, Targets
```
Upstream files changed are listed in `docs/FORK.md`. Phase 1 touches only `.gitignore`, `settings.gradle.kts`,
`app/build.gradle.kts` and `SplashActivity`. Phase 2 adds hooks in `SmsReceiver`, `ReceiverUtils` (remove the
drop), `MainActivity` (menu entries), the conversation list (filter hidden threads), `ThreadAdapter` and
`NotificationHelper`. Manifest entries go in `smart/`, not in upstream's `AndroidManifest.xml`.

---

## 3. Message model

```kotlin
data class IncomingMessage(
    val senderRaw: String,          // exactly as delivered: "+972501234567", "0501234567", "DHL", "3011"
    val senderNormalized: String,   // NUMBER → E.164 ("+972501234567"); otherwise trimmed + uppercased
    val senderKind: SenderKind,     // NUMBER | SHORT_CODE | ALPHANUMERIC
    val isKnownContact: Boolean,
    val hasOutgoingInThread: Boolean, // user has written to this sender before
    val body: String,               // full reassembled text
    val simSlot: Int?,              // 0/1, null if unknown
    val timestamp: Long,
    val providerId: Long?,          // content://sms _id (null in shadow mode and in the tester)
    val threadId: Long?,
)
```
- **SenderKind**: contains any letter (Latin or Hebrew) → `ALPHANUMERIC`; digits (optional leading `+`) with
  ≤ 6 digits → `SHORT_CODE`; otherwise `NUMBER`.
- **Normalization** (`SenderNormalizer`, no libphonenumber): strip spaces, `-`, `(`, `)`. `00…` → `+…`.
  A leading `0` + default country (setting, defaulted from the SIM country, e.g. IL → `+972`) → `+972…`.
  Alphanumeric senders: `trim().uppercase()`.

---

## 4. Rules (shared by spam and forwarding)

```kotlin
data class Rule(
    val id: String, val name: String, val list: RuleList, val enabled: Boolean, val priority: Int,
    val match: MatchMode,                 // ALL | ANY
    val conditions: List<Condition>,
    val action: Action,                   // ALLOW | MUTE | BLOCK | FORWARD | DENY
    val targetIds: List<String> = emptyList(),   // FORWARD only
    val forwardHidden: Boolean = false,          // FORWARD only: also forward messages verdict=BLOCK
)
enum class RuleList { ALLOW, SPAM, AI_EXCLUDE, FORWARD_DENY, FORWARD }
data class Condition(val field: Field, val op: Op, val value: String, val negate: Boolean = false)
enum class Field { SENDER, BODY, SENDER_KIND, CONTACT, SIM }
enum class Op { EQUALS, STARTS_WITH, ENDS_WITH, CONTAINS, REGEX, ANY_OF }   // ANY_OF = newline-separated list
```
Matching semantics (all case-insensitive unless the regex says otherwise):
- `SENDER`: tested against **both** `senderRaw` and `senderNormalized`. A match on either counts. `EQUALS` on
  numbers compares normalized forms, so `050-123-4567` equals `+972501234567`.
- `BODY`: `CONTAINS`/`ANY_OF` are case-insensitive substrings (Hebrew-safe). `REGEX` uses Kotlin `Regex` with
  `IGNORE_CASE` + `DOT_MATCHES_ALL` by default. The first `BODY REGEX` condition that matches exposes its
  capture groups to forwarding templates.
- `SENDER_KIND`: value `NUMBER|SHORT_CODE|ALPHANUMERIC`. `CONTACT`: `KNOWN|UNKNOWN`. `SIM`: `0|1`.
- `negate` inverts one condition. A rule with zero conditions never matches. An invalid regex is rejected when
  the rule is saved (and at runtime it is treated as "no match" and logged).

### 4.1 Spam pipeline (first decisive match wins)
| Layer | Source | Result |
|---|---|---|
| L0 Allow | `ALLOW` rules; optional "known contacts always allowed" (default ON); optional "threads I replied to are allowed" (default ON) | ALLOW, stop |
| L1 Sender | `SPAM` rules whose conditions use no `BODY` field | MUTE / BLOCK, stop |
| L2 Content | `SPAM` rules with at least one `BODY` condition | MUTE / BLOCK, stop |
| L3 AI | only if AI is enabled and `AiGate` passes (§5) | ALLOW / MUTE / BLOCK by thresholds |
| default | | ALLOW |

Within a layer, rules are evaluated by `priority` (drag-to-reorder in the UI). The layer number is derived from
the conditions, not stored. The UI shows L1 and L2 as two tabs ("Senders", "Words & regex").

### 4.2 Actions
- **ALLOW**: normal notification and inbox.
- **MUTE**: the thread appears in the inbox and stays unread. The notification goes to a separate
  **"Muted messages"** channel (`IMPORTANCE_LOW`: no sound, vibration or heads-up). Option: auto-mark read.
- **BLOCK (hide)**: no notification. The message is hidden (§6). It is never deleted, always restorable, and
  shows its reason ("Rule: Loans" / "AI 0.93: promotional loan offer").

### 4.3 Learning shortcuts
From a thread or the spam folder: **Block sender**, **Mute sender** → L1 rule `SENDER EQUALS <normalized>`.
**Not spam** → restore + `ALLOW` rule for the sender. **Create forwarding rule from this message** → editor
prefilled with `SENDER EQUALS` and a suggested body regex. Every shortcut opens the rule editor prefilled; it
never saves silently.

---

## 5. Layer 3: bring-your-own AI

### 5.1 Gate (`AiGate`, all must hold, else skip AI → ALLOW)
- AI is enabled and a provider is configured.
- Not a known contact. The user has never written to this sender.
- No `AI_EXCLUDE` rule matches (the user's "never send to AI" list: banks, government, health, 2FA services).
- `OtpDetector` says it is **not** a pure OTP message: length < 160, a 4–8 digit code, an OTP keyword
  (`code|otp|verification|password|קוד|אימות|סיסמה`), and **no URL**. OTPs are never sent to AI.

### 5.2 Sanitizer (deterministic, in `:engine`, heavily unit-tested in Hebrew + English)
| Element | Example | Output |
|---|---|---|
| Codes (4–8 digits standing alone) | `קוד 849201` | `קוד [CODE_6]` |
| Long digit runs ≥ 9 (cards, IDs, accounts; spaces/dashes allowed inside) | `4580 1234 5678 9012` | `[NUM_16]` |
| Email | `a@b.com` | `[EMAIL]` |
| Phone numbers in body | `050-1234567` | `[PHONE]` |
| URL query + fragment | `https://x.co/login?t=eyJ…#a` | `https://x.co/login?[QUERY]` |
| URL path segments with a digit, mixed case, or length > 15 | `https://bit.ly/3xK9pQz` | `https://bit.ly/[TOKEN]` |
Scheme and host are always kept (phishing domains, shorteners and TLDs are the strongest spam signals).
URL parsing is done in pure Kotlin (regex + `java.net.URI`), not `android.net.Uri`, so it is JVM-testable.
Sender in the prompt: alphanumeric IDs are sent as is. Numbers are reduced to a shape, e.g. `NUMBER (+972 mobile)`.

### 5.3 Provider contract
```kotlin
interface AiProvider {
    suspend fun classify(req: AiRequest, timeoutMs: Long): AiVerdict   // throws on network/parse error
    suspend fun test(): String                                         // "OK: model=… latency=…"
}
data class AiVerdict(val action: Action, val confidence: Double, val reason: String)
```
- Request: system prompt (built in, editable) + **user policy** (free text, e.g. "Political campaign SMS → mute.
  Anything about loans → block.") + sanitized sender and body. The model must reply with JSON
  `{"action":"allow|mute|block","confidence":0..1,"reason":"…"}`. The parser extracts the first `{…}` and
  tolerates code fences.
- Thresholds (settings): BLOCK if `action==block && confidence ≥ 0.85`. MUTE if `action∈{block,mute} &&
  confidence ≥ 0.60`. Else ALLOW.
- Providers: `OpenAiCompatibleProvider(baseUrl, apiKey?, model)` (`POST {baseUrl}/chat/completions`,
  `response_format: json_object` when supported) and `AnthropicProvider(apiKey, model)` (`POST /v1/messages`,
  default model `claude-haiku-5-5`). Both use plain OkHttp (no vendor SDK).
- **Audit log**: every call stores the exact sanitized text sent, provider, model, latency, the raw reply and
  the verdict. It can be viewed in the app and cleared.

---

## 6. Hidden / muted storage

Room database `smart.db` (separate from Fossify's `messages.db`):
```
message_verdict(providerId PK, threadId, isMms, action, layer, ruleId?, reason, aiConfidence?,
                userOverride: NONE|RESTORED|HIDDEN, createdAt)
thread_state(threadId PK, hidden: Boolean, updatedAt)       -- derived cache, recomputed on each verdict
rule(...), forward_target(...), forward_log(...), ai_log(...), shadow_log(...)
```
- **Thread visibility**: a thread is in the **Spam folder** when its latest incoming message is BLOCK (and not
  restored) and the user has never replied in it. A later ALLOW message brings the thread back to the inbox.
- Inside a visible thread, hidden messages are shown collapsed: "Hidden by *Loans* · tap to show".
- The inbox gets a filter chip row: **All · Unread · Muted**. The **Spam** folder sits in the main menu next to
  Fossify's Archive and Recycle bin, with a count badge.
- Search: Fossify search plus a toggle "include spam".
- Spam is never auto-deleted. Optional setting (default OFF): move spam older than N days to Fossify's Recycle
  bin.

---

## 7. Forwarding

### 7.1 Order of checks (`ForwardPlanner`)
1. **Global deny-list** (`FORWARD_DENY` rules). Any match → no forwarding at all, logged as "denied by X" (only
   when a forwarding rule had matched; the log keeps no payload). No forwarding rule can override it. A deny
   rule with an invalid regex denies everything (fail closed). Seeded defaults (editable): body regex
   `(?i)(bank|בנק|password|סיסמה|reset|איפוס|gov\.il|כרטיס אשראי)`, and a second one for sign-in codes
   ("verification code", "OTP", "קוד אימות"…, see `engine/.../Defaults.kt`) that leaves parcel pickup codes
   alone. A rule built with the shortcut "deny sender" adds `SENDER EQUALS`.
2. Verdict BLOCK → skip, unless the rule has `forwardHidden`.
3. **Loop guard**: skip if the sender equals any SMS target number (normalized). Also skip if the body starts
   with an SMS template prefix we produce, or if its hash was forwarded in the last 10 min.
4. All matching `FORWARD` rules fire (not first-match), deduplicated per target.
5. **Rate limit** per target: default 30 per hour. Over the limit → logged, not sent.

### 7.2 Targets
```kotlin
sealed interface ForwardTarget {
  data class Webhook(val id, val name, val url, val headers: Map<String,String> /* values may be secret refs */,
                     val hmacSecretRef: String?, val bodyTemplate: String, val allowLan: Boolean)
  data class Sms(val id, val name, val number: String, val simSlot: Int?, val template: String)
}
```
- **Webhook**: HTTPS required, except LAN/private addresses when `allowLan` (`http://192.168.x.x`, `*.local`).
  POST, `Content-Type: application/json`. Default body:
  ```json
  {"sender":"{{sender}}","senderKind":"{{senderKind}}","body":"{{body}}","receivedAt":"{{timestampIso}}",
   "sim":{{sim}},"rule":"{{rule}}","match":{{matchJson}}}
  ```
  Placeholders: `sender senderKind body timestamp timestampIso sim rule contactName match.N match.<name>
  matchJson`. Values are JSON-escaped when inserted into a JSON template. The rendered template must parse as
  JSON (checked on save). Signature (optional): `X-SmsManager-Timestamp: <unix>` and `X-SmsManager-Signature:
  sha256=<hex HMAC-SHA256(secret, "<unix>.<body>")>`. Success = 2xx. 4xx except 408/429 = permanent failure.
  Others retry.
- **SMS**: `SmsManager` (via Fossify's `SmsSender`) on the chosen SIM. Default template
  `FWD {{sender}}: {{body}}`, truncated to 3 parts. The sent copy is written to that thread like any outgoing
  message, so it is visible.
- **Secrets** (API keys, auth header values, HMAC secrets) live in `SecretStore`: Keystore AES-GCM,
  `secrets.xml` excluded from backup. Copy CallScribe's `SecretStore` (`app/src/main/java/app/callscribe/data/Settings.kt`).
- **Log** `forward_log`: time, message, rule, target, attempt #, status (QUEUED/SENT/FAILED/DENIED/RATE_LIMITED/
  LOOP), HTTP code or SMS result, error, rendered payload (shown with a reveal tap). Failed items have a
  **Retry** button. Retention: 30 days.

---

## 8. Rule Tester (sandbox)
Inputs: sender, body, SIM, known-contact toggle, and "pretend I replied before". It can also be opened prefilled
from any real message ("Test rules on this message"). It shows:
1. Spam result: layer, rule or AI, and action. For each rule: matched / not matched, and which condition failed.
2. AI gate outcome, plus the **exact sanitized payload** that would be sent. A "Call AI now" button does a real
   call.
3. Forwarding: whether the deny-list hit, matched rules, and each target's **rendered payload**. Nothing is sent
   unless "Send test" is pressed.

Also **"Re-run rules on last N messages"**: a dry-run over existing inbox history that shows what would be
hidden, muted or forwarded. It can then apply the hide/mute verdicts (never forwarding).

---

## 9. Privacy & safety
- No backend. The only network calls go to the user's AI provider and the user's forwarding targets.
- Never send to AI: known contacts, replied threads, `AI_EXCLUDE`, OTP-only messages. Everything else is
  sanitized first and audit-logged.
- Never forward past the deny-list. Forwarding is off until the user creates a rule.
- Backup: `smart.db` (rules, verdicts, logs) **is** included in Android backup. `secrets.xml` is excluded.
  Rules export/import as JSON: secrets are excluded by default, with an optional passphrase-encrypted include.
- Logs never print message bodies or secrets in release builds (`Logx` pattern from CallScribe).
- Before switching the default SMS app: export all messages with Fossify's built-in **Export** to a file on the
  PC. Turn off **RCS / "Chat features"** in Samsung Messages and Google Messages, so contacts' messages arrive as
  SMS.

---

## 10. Baseline client features (inherited from Fossify. Verify each on the phone in Phase 2)
Threads, contact names and photos, send/receive SMS and MMS (group MMS), delivery reports, dual-SIM selection,
search, archive, recycle bin, scheduled send, notifications with direct reply and mark-as-read, pinned threads,
blocked-number import/export, message export/import, Hebrew RTL. **To add**: "Copy code" action on OTP
notifications and thread bubbles (uses `OtpDetector`), the Spam folder, the Muted filter, and the rule shortcuts
in the thread menu.
