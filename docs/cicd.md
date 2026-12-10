# CI/CD and installing on a phone

Adapted from CallScribe's pipeline. One workflow, `.github/workflows/ci.yml`:

| Trigger | What happens |
|---|---|
| PR to `main`, manual run | `:engine:test` + `:app:testFossDebugUnitTest`, debug APK (`app.smsmanager.debug`) as a run artifact for 3 days. |
| Push to `main` (code, not only docs) | Same tests, then the signed R8 release APK (`app.smsmanager`) and a **GitHub Release** `v0.1.N` with the APK and R8's mapping file attached. |

## Installing on your main phone
Each release's notes start with a direct link to its APK. Open it on the phone (anywhere, no PC needed), allow
installs from the browser once, and install. `https://github.com/YuvalWS/sms-manager/releases/latest` always shows
the newest one. Installing a newer release keeps the app's data, because every release is signed with the same key.

The release app (`app.smsmanager`) is separate from the debug app on the test phone (`app.smsmanager.debug`); both
can be installed side by side.

## Versions
`smsManagerVersion` in `app/build.gradle.kts` is the human part (`0.1`). CI passes `-PbuildNumber=N` where N is the
highest `v*` release number + 1: versionName `0.1.N`, versionCode `1000 + N` (above upstream's 27, so a CI build
installs over a local one). Local builds are `0.1.0-local`, code 1000.

## Signing
The release key is the same one CallScribe uses (`%USERPROFILE%\callscribe-release.jks`, backed up in your password
manager). CI reads four repository secrets and refuses to publish without them (an APK signed with any other key
could never be updated):

| Secret | Value |
|---|---|
| `SIGNING_KEYSTORE_BASE64` | the `.jks` file, base64 |
| `SIGNING_STORE_PASSWORD` | keystore password |
| `SIGNING_KEY_ALIAS` | `callscribe` |
| `SIGNING_KEY_PASSWORD` | key password (same as the store password for a PKCS12 keystore) |

Set them once (PowerShell, in the repo folder; the password commands prompt, so nothing lands in history):

    [Convert]::ToBase64String([IO.File]::ReadAllBytes("$HOME\callscribe-release.jks")) | gh secret set SIGNING_KEYSTORE_BASE64
    gh secret set SIGNING_STORE_PASSWORD
    gh secret set SIGNING_KEY_ALIAS --body callscribe
    gh secret set SIGNING_KEY_PASSWORD

## Release notes
Commits since the previous `v*` tag. For the first release, commits since tag `upstream-base` (the Fossify commit the
fork started from), so Fossify's own history is not listed.

## Debugging a phone without adb
- **Activity log** (in the app): every message, what was decided, by which rule, and what forwarding did.
- **Diagnostics** (in the app): the `SmsManager` log lines plus errors with stack frames and crashes, kept in
  `files/diagnostics.log` (256 KB, one older file). No message text or numbers. **Share** sends it as text.
- Release builds are shrunk by R8: decode stack traces with `retrace` and the release's `mapping.txt.gz`.
