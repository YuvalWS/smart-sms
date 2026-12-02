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
| `app/build.gradle.kts` | One block before `detekt {}`: `applicationId = "app.smsmanager"` (namespace and `gradle.properties` stay upstream's) and the dependency on `:smart`. |
| `app/src/main/kotlin/org/fossify/messages/activities/SplashActivity.kt` | Two lines: while we are not the default SMS app, the launcher opens SMS Manager Home (`SmartLaunch`). |

## Where our code lives (never conflicts)
| Path | What |
|---|---|
| `engine/` | Pure Kotlin rules, spam layers, forwarding plan, with unit tests. |
| `smart/` | Android library: database, SMS receiver, forwarding workers, Compose screens, debug hook. Its manifest merges into the app's. |
| `app/src/foss/AndroidManifest.xml` | New file in an upstream folder: renames the app to "SMS Manager". |
| `docs/`, `PLAN.md`, `CLAUDE.md`, `AGENTS.md` | Our docs. |

`:smart` cannot see `:app` classes. When a later phase needs Fossify's code, call into `:smart` from the upstream
hook, or declare an interface in `:smart` and implement it in a new file under `app/src/main/kotlin/app/smsmanager/`.
