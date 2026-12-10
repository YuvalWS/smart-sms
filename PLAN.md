# SMS Manager — Implementation Plan

Read [`docs/DESIGN.md`](docs/DESIGN.md) first: it is the source of truth for behaviour. This file is the build order.
Written for an implementing agent (e.g. Claude Sonnet). **Finish each phase's acceptance before starting the next.**
After each phase: run the tests, install on the phone, then commit on a branch and stop for the user to try it.

## Ground rules
- **The phone holds the user's real SMS.** Never uninstall the app, clear its data, or delete anything from
  `content://sms`. No code path may call `delete` on the SMS/MMS provider, except Fossify's own user-initiated
  delete and recycle bin.
- Keep upstream Fossify files changed as little as possible. Put new code in `smart/` (Android library, package
  `app.smsmanager`) and `engine/`. Every upstream file you touch gets a one-line entry in `docs/FORK.md`
  (file → why).
- All matching/sanitizing/template logic goes in `:engine` (pure Kotlin, no `android.*` imports) with JUnit
  tests. Android code stays thin.
- Secrets are never logged, printed or committed. Test keys go in the gitignored `.env`.

## Toolchain (same as CallScribe)
- `$env:JAVA_HOME='C:\Users\yuval\Android\jdk21'`. SDK: `C:\Users\yuval\Android\Sdk`. `local.properties`:
  `sdk.dir=C\:\\Users\\yuval\\Android\\Sdk`.
- Test + build: `.\gradlew.bat :engine:test :app:testFossDebugUnitTest :app:assembleFossDebug`
- Install (keeps data): `C:\Users\yuval\Android\Sdk\platform-tools\adb.exe install -r <apk under app\build\outputs\apk\foss\debug\>`
- Logs: `adb logcat -s SmsManager:*`

---

## Status (2026-12-10)
Phase 2 is built on branch `phase-2-default`. The test phone (SM-G781B, no active SIM) now has SMS Manager as its
default SMS app. Checked there with `DEBUG_DELIVER`: a block rule hides the conversation (no notification, listed
in the Spam folder with its rule, Restore brings it back), a mute rule posts on the "Muted messages" channel, an
allowed DHL message gets a "Copy 4821" action, and a 3-part message arrives joined. Webhook forwarding checked
with `tools/webhook_receiver.py` over `adb reverse`: DHL and a 2-part Hebrew IsraelPost message arrive signed and
intact; a Hebrew sign-in code from IsraelPost is denied; a Hebrew keyword rule (`הימורים`) hides. Not yet checked:
real carrier SMS, a second SIM, MMS, SMS forwarding targets, and the week of daily use.

Release pipeline and logs (2026-12-10): `.github/workflows/ci.yml` (tests on PRs, signed release + GitHub Release on
`main`, see `docs/cicd.md`); an R8 release build was built and launched on the test phone. The spam log became the
Activity log of both modes (DB v3), and a Diagnostics screen shows and shares the log file and crashes. Not yet done:
a real GitHub run (needs the repo and signing secrets). Shadow mode keeps working whenever another app is the default. Differences from the Phase 2 steps below:
- Built: the receive hook (no more dropped messages; Fossify's blocked words and "block unknown" become rules once,
  when the inbox first opens), the muted notification channel, "Copy code" on notifications, hidden conversations
  left out of the inbox, the Spam folder, "Spam & forwarding…" in a conversation's menu, "Check past messages",
  and "Become the default SMS app…" on Home (with the backup / RCS checklist).
- Not built yet (moved to Phase 4): the All · Unread · Muted filter chips, collapsing a hidden message inside a
  visible conversation, and an "include spam" search toggle (search already finds hidden conversations).
- Numbers in Android's own blocked list are still dropped by Android before any app sees them; they are not
  turned into rules.
- MMS: Fossify's drops are removed, but rules do not run on MMS yet (Phase 4).

## Status (2026-12-02)
Phases 0 and 1 are built. Phase 0 is accepted on the phone (SM-G781B, Android 13): it installs next to Samsung
Messages and opens. Phase 1 acceptance is still open; only two injected test messages have run there (no targets or
forward rules yet). Differences from the steps below:
- Android code is in the `:smart` library, not under `app/`. The app id is set in `app/build.gradle.kts`, so
  `gradle.properties` and the namespace are untouched; the name is set in `app/src/foss/AndroidManifest.xml`.
- No navigation-compose (a small back stack instead) and rules are reordered with arrows, not by dragging.
- Home has no "Become default" button until Phase 2: until the receive hook exists, becoming default would stop
  forwarding.
- A second deny rule is seeded for sign-in codes (DESIGN §7.1).

## Phase 0 — Fork and build (half a day)
1. `git clone https://github.com/FossifyOrg/Messages.git C:\Users\yuval\git\sms-manager`. Rename the remote:
   `git remote rename origin upstream`. Create branch `main` from upstream `main`. Copy in `PLAN.md`,
   `docs/DESIGN.md` and `CLAUDE.md` from the design session. Add `docs/FORK.md`.
2. `gradle.properties`: `APP_ID=app.smsmanager`. `app/build.gradle.kts`: set `namespace = "org.fossify.messages"`
   explicitly (it currently reads `APP_ID`, and changing it would break every `R` import). Keep
   `applicationIdSuffix = ".debug"` for debug. App name string → "SMS Manager". Use flavor `foss` only.
3. Add the `:engine` module (`kotlin("jvm")`, JUnit 4, kotlinx-serialization-json) to `settings.gradle.kts`
   and as an `implementation(project(":engine"))` dependency of `:app`.
4. Enable Compose in `:app` (compose plugin, BOM, material3, activity-compose, lifecycle-viewmodel-compose,
   navigation-compose, the same versions as CallScribe's `app/build.gradle.kts`). Add WorkManager and OkHttp.
5. Build and install the debug APK. Do **not** make it the default SMS app.

**Accept:** the build is green, "SMS Manager" installs next to Samsung Messages, and it opens.

## Phase 1 — Engine + shadow mode + forwarding (main value, zero risk)
Engine (`:engine`, all with unit tests):
1. `model/*` exactly as in DESIGN §3–4, §7.2. Use `@Serializable` for Rule/Condition/targets (stored as JSON).
2. `SenderNormalizer` + `SenderKind`. Tests: `0501234567`/`+972-50-123-4567`/`00972501234567` → same E.164;
   `DHL`, `IsraelPost`, `בנק הפועלים` → ALPHANUMERIC; `3011`, `*6900` → SHORT_CODE.
3. `ConditionMatcher` + `RuleEvaluator` (ALL/ANY, negate, sender raw+normalized, regex flags, capture groups,
   invalid regex = no match). The result explains each condition (the tester needs it).
4. `SpamClassifier` L0–L2 (DESIGN §4.1). Returns `Verdict(action, layer, ruleId, reason)`.
5. `ForwardPlanner` (DESIGN §7.1): deny-list, BLOCK skip, `LoopGuard`, `RateLimiter` (clock injected), all
   matching rules, dedupe per target. `Template` rendering with JSON escaping and `match.N`/`match.name`.
   Tests: a deny-list hit beats a matching forward rule; Hebrew body escaping; loop on own number.
6. `OtpDetector` (needed for the deny-by-default heuristics later and the Copy-code action).

App:
7. `SmartDb` (Room, `smart.db`, schemas exported): `rule`, `forward_target`, `forward_log`, `shadow_log`,
   `message_verdict`, `thread_state`, `ai_log` (create all tables now; later phases fill them).
   `SecretStore` copied from CallScribe `data/Settings.kt` (rename the alias to `smsmanager_secrets`).
   `data_extraction_rules.xml` / `backup_rules.xml`: exclude `secrets.xml`.
8. `ContactLookup` (PhoneLookup on the address; `hasOutgoingInThread` via `content://sms` `type=2` for the
   thread or address).
9. `MessagePipeline.process(msg, mode)` → classify → store the verdict (`shadow_log` in SHADOW) → plan forwards
   → enqueue `ForwardWorker`.
10. `ShadowSmsReceiver` (`SMS_RECEIVED`, `RECEIVE_SMS` runtime permission, skip when we are default; join the
    multipart PDUs the same way Fossify's `SmsReceiver` does; `goAsync()`).
11. `ForwardWorker`: webhook (OkHttp, 15 s timeout, HMAC, LAN rule, retry policy from DESIGN §7.2) and SMS
    (Fossify `SmsSender` / `SmsManager` with `subscriptionId` from the SIM slot). Writes `forward_log`.
12. Compose UI (launched from the launcher when not default; DESIGN §2.2): **Home**, **Rules** (tabs: Allow ·
    Senders · Words & regex · Forward · Forward deny · AI exclude), **Rule editor** (conditions list, live regex
    validation, "test against a sample"), **Targets** (webhook/SMS editors, "Send test"), **Tester** (DESIGN §8,
    without AI), **Forwarding log** (with Retry), **Shadow log** ("would mute/hide" per message).
13. Seed the defaults on first run: the forward deny-list regex (DESIGN §7.1). No forwarding rules.
14. Debug hook `app/src/debug/.../DebugReceiver.kt` (pattern from CallScribe):
    `adb shell am broadcast -n app.smsmanager.debug/app.smsmanager.debug.DebugReceiver -a app.smsmanager.DEBUG_INJECT --es sender DHL --es body "..."`
    runs the pipeline in SHADOW mode on a fake message (no provider write) and logs the verdict and forward
    plan. `DEBUG_DUMP` logs the rule counts and last log rows.

**Accept** (on the phone, with Samsung still the default app):
- Webhook rule `SENDER REGEX (?i)^(dhl|israelpost|aliexpress)$` → target = a test endpoint (the user's Home
  Assistant webhook or a webhook.site URL that the user chooses). Inject via adb → the payload arrives with the
  correct HMAC.
- An injected message whose body has "סיסמה" or "bank" **and** matches the forward rule → `DENIED` in the log,
  nothing sent.
- A real SMS from a friend → appears in the shadow log as ALLOW, and is not forwarded.
- SMS target to the user's second number works, and a reply from that number is not re-forwarded.
- `:engine` tests cover every row in DESIGN §4 and §7.1.

## Phase 2 — Become the default SMS app; mute and hide
1. `ReceiverUtils`/`SmsReceiver`: **remove the early returns** (keyword, blocked number, block-unknown) so every
   message is saved. Call `MessagePipeline.process(msg, DEFAULT)` after `insertNewSMS`, inside `runCatching`.
   One-time migration on upgrade: Fossify blocked keywords → SPAM/BLOCK rules (`BODY CONTAINS`). Blocked
   numbers → SPAM/BLOCK rules (`SENDER EQUALS`). Block-unknown ON → a rule `CONTACT UNKNOWN` → MUTE (tell the
   user to choose).
2. `NotifyPolicy`: ALLOW → Fossify notification. MUTE → the same notification on the new channel
   `muted_messages` (IMPORTANCE_LOW). BLOCK → none. Add a "Copy code" notification action when `OtpDetector`
   finds a code.
3. Hidden threads: filter `thread_state.hidden` out of Fossify's conversation list query/adapter. Add a
   **Spam** screen (Compose list of hidden threads + reason + Restore / Not spam / Block sender). Hidden
   messages are collapsed in `ThreadAdapter`. Filter chips All · Unread · Muted. Add "include spam" to search.
4. Thread menu: Block sender · Mute sender · Not spam · Create forwarding rule · Test rules on this message.
5. Tester: "Re-run rules on last N messages" (dry run → apply hide/mute only).
6. `MainActivity`: when not default, route to SMS Manager Home (keep the "Become default" button).

**Before switching on the phone (user + agent together):** export all messages with Fossify Export to a file
and copy it to the PC. Turn off RCS/"Chat features" in Samsung Messages and Google Messages. Then set SMS
Manager as the default.

**Accept:** a week of daily use. Check send/receive, multipart Hebrew, MMS image receive, dual SIM, direct reply
from a notification, search, and a scheduled message. Spam rules hide and mute correctly. Restore works. No
message is missing compared with the backup count (`content://sms` count before and after).

## Phase 3 — Layer 3 AI + sanitizer
1. `:engine` `Sanitizer` + `UrlSanitizer` (DESIGN §5.2), `AiGate`, `AiPrompt`, `AiVerdictParser`, and the
   threshold mapping. Tests: ≥ 30 fixtures (Hebrew/English: OTPs, bank alerts, bit.ly spam, loans, betting,
   deliveries with tracking links, magic links), asserting the exact sanitized output.
2. `AiProvider` + `OpenAiCompatibleProvider` + `AnthropicProvider` (OkHttp. Reuse the request/response handling
   ideas from CallScribe `providers/openrouter/OpenRouterAnalyzer.kt` and `providers/HttpLog.kt`, but **do not**
   add the anthropic-java SDK).
3. Pipeline: when L0–L2 give no decision and the gate passes → classify inline with a 5 s timeout (DESIGN §2.1),
   fail-open. Write `ai_log`.
4. UI: **AI settings** (enable, provider, base URL, key, model, Test, policy text, thresholds, "send sender ID"
   toggle), **AI log** viewer + Clear. The Tester shows the sanitized payload and has a "Call AI now" button.

**Accept:** with airplane mode during a test SMS, delivery is normal within ~5 s. The AI log shows no raw codes,
emails or URL tokens. The re-run dry run over the last 200 messages shows sensible verdicts.

## Phase 4 — Polish
MMS hook in `MmsReceiver` (text parts as the body). Rules export/import (JSON; secrets only with a passphrase).
Optional auto-recycle of old spam. Battery check (`adb shell dumpsys batterystats`) after a week. README with
the setup steps, and a CI workflow adapted from CallScribe `.github/workflows/ci.yml`. Periodic
`git fetch upstream && git merge upstream/main`, guided by `docs/FORK.md`.
