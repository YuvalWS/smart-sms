# SMS Manager — agent instructions

Fork of Fossify Messages (GPL-3.0) with a rules engine: 3-layer spam filter (mute/hide, never delete) and
rule-based forwarding to webhooks/SMS. Read `docs/DESIGN.md` and `PLAN.md` first.
Principles: bring-your-own AI, no backend, never delete or lose an SMS, sensitive messages never forwarded.

## Build & test (Windows, PowerShell, no Android Studio)
- JDK: `$env:JAVA_HOME='C:\Users\yuval\Android\jdk21'`; SDK: `C:\Users\yuval\Android\Sdk`.
- A fresh checkout/worktree needs the gitignored `local.properties`: `sdk.dir=C\:\\Users\\yuval\\Android\\Sdk`
- Test + build: `.\gradlew.bat :engine:test :app:testFossDebugUnitTest :app:assembleFossDebug`
- Install (keeps data): `C:\Users\yuval\Android\Sdk\platform-tools\adb.exe install -r --user 0 <apk in app\build\outputs\apk\foss\debug\>`
  (the phone has a second Android user, 150, that the adb shell may not access).
- Two adb devices may be listed (the phone over USB and a TV on Wi-Fi): pass `-s RZCRA0ES95K` (SM-G781B, an old
  test phone that is now the default SMS app there).
- Debug adb hooks: `smart/src/debug/.../DebugReceiver.kt` (doc comment has the commands).
  `DEBUG_DELIVER` hands fake network PDUs to Fossify's real `SmsReceiver` (default mode: saved, ruled, notified);
  `DEBUG_INJECT` runs the pipeline only (shadow mode, nothing saved); `DEBUG_ADD_RULE` / `DEBUG_CLEAR_TEST_RULES`
  manage `[test]` rules and targets; `DEBUG_ADD_WEBHOOK` adds a target; `--es body64` passes Hebrew safely;
  `DEBUG_DUMP` logs counts. Webhook tests stay on this PC: `adb reverse tcp:8787 tcp:8787` +
  `python -I tools/webhook_receiver.py` (checks the HMAC; secret `SMS_WEBHOOK_SECRET` in `.env`). Screens: `adb exec-out screencap -p > file.png`.
- CI/releases: `docs/cicd.md`. A push to `main` publishes a signed release; the debug app (`.debug`) is what the
  test phone runs. In-app Diagnostics reads `files/diagnostics.log` (`adb shell run-as app.smsmanager.debug cat files/diagnostics.log`).
- Test keys/URLs live in the gitignored `.env` — never commit, print or type them into the app.

## Hard rules
- The test phone holds the user's real SMS: never uninstall the app, clear its data, or delete from `content://sms`.
- Pure logic goes in `:engine` (no `android.*`), with unit tests. New Android code goes in the `:smart` module
  (`smart/`, package `app.smsmanager.*`).
- Keep upstream merges clean: prefer new files to edits. Every upstream Fossify file you modify gets a line in
  `docs/FORK.md`.
- In `SmsReceiver`/`MmsReceiver`, the provider write happens first; our pipeline runs after it in `runCatching`.
