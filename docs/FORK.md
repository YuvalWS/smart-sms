# Fork notes

SMS Manager is a fork of [FossifyOrg/Messages](https://github.com/FossifyOrg/Messages) (GPL-3.0).
Remote `upstream` points there.

## Taking upstream updates
```powershell
git fetch upstream
git merge upstream/main
```
Then run the test and build command from `CLAUDE.md`. Our own commits mean this is a merge, not a literal
fast-forward; it stays conflict-free as long as the list below stays this short.

After a merge, check:
- A conflict can only be in a file listed below: keep upstream's version and re-add our lines.
- `SplashActivity` still goes through `SmartLaunch` (otherwise the launcher opens Fossify's inbox).
- If the build says two versions of a library clash, `smart/build.gradle.kts` is the place to align ours.

## Upstream files we modify
One line per file: path → why. Keep this list short.

| File | Why |
|---|---|
| `.gitignore` | Ignore `.env` (test keys and URLs). |
| `settings.gradle.kts` | One line: include `:engine` and `:smart`. |
| `app/build.gradle.kts` | One block before `detekt {}`: `applicationId = "app.smsmanager"` (namespace and `gradle.properties` stay upstream's), the dependency on `:smart`, and our version (`smsManagerVersion`, `-PbuildNumber`). |
| `app/src/main/kotlin/org/fossify/messages/activities/SplashActivity.kt` | Two lines: while we are not the default SMS app, the launcher opens SMS Manager Home (`SmartLaunch`). |
| `app/src/main/kotlin/org/fossify/messages/receivers/SmsReceiver.kt` | Removed the keyword / unknown-number drops (they are rules now). After the message is saved, `SmartHooks.onSmsSaved` runs the rules; its answer picks normal, silent or no notification. |
| `app/src/main/kotlin/org/fossify/messages/receivers/MmsReceiver.kt` | Same drops removed (`isContentBlocked` = false; `isAddressBlocked` keeps Android's blocked list only). |
| `app/src/main/kotlin/org/fossify/messages/helpers/NotificationHelper.kt` | `silent` (muted channel) and `code` ("Copy code" action) parameters on `showMessageNotification`. |
| `app/src/main/kotlin/org/fossify/messages/extensions/Context.kt` | `showReceivedMessageNotification` passes `silent` and `code` through. |
| `app/src/main/kotlin/org/fossify/messages/activities/MainActivity.kt` | Inbox list goes through `FossifyHooks.visible` (hides the spam folder); "SMS Manager" menu entry. |
| `app/src/main/kotlin/org/fossify/messages/activities/ThreadActivity.kt` | "Spam & forwarding…" menu entry. |

## Where our code lives (never conflicts)
| Path | What |
|---|---|
| `engine/` | Pure Kotlin rules, spam layers, forwarding plan, with unit tests. |
| `smart/` | Android library: database, SMS receiver, forwarding workers, Compose screens, debug hook. Its manifest merges into the app's. |
| `app/src/foss/AndroidManifest.xml` | New file in an upstream folder: renames the app to "SMS Manager". |
| `app/src/main/kotlin/app/smsmanager/bridge/FossifyHooks.kt` | New file: the only code that needs Fossify's types (`Conversation`, `config`, `refreshConversations`). Upstream files call it in one line each. |
| `docs/`, `PLAN.md`, `CLAUDE.md`, `AGENTS.md` | Our docs. |

`:smart` cannot see `:app` classes. When a later phase needs Fossify's code, call into `:smart` from the upstream
hook, or declare an interface in `:smart` and implement it in a new file under `app/src/main/kotlin/app/smsmanager/`.

Upstream's `.github/workflows/*` and `dependabot.yml` are deleted (they call FossifyOrg's shared workflows); ours is
`.github/workflows/ci.yml`. On an upstream merge, take our side for `.github/`.
