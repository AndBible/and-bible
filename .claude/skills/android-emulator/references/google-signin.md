# Signing in to a real Google account (Drive sync checks)

Runtime checks of Google Drive sync need the shared test account. It exists for these checks: sign in, sync and merge with
it without asking. Ask the maintainer only for their interactive steps (https://g.co/verifyaccount, loopback URL relay).
Anchor: `scripts/google-test-signin.sh` (`login | status | authorize`; usage in its header).

## Setup

- **Credentials:** `.local/google-drive/test-account.txt` (line 1 email, line 2 password, mode 600), written by the
  maintainer. Type it, never print, log or commit it, and do not delete it at task end (later containers reuse it).
- **Chrome profile:** `.local/google-drive/chrome-profile` (`login` once; later runs reuse it). A profile copied from a
  destroyed container can carry a `SingletonLock`: use a scratch copy (`cp -a`, drop `Singleton*`) rather than breaking a lock
  a live container may hold.
- **Front-load** all interactive sign-ins back-to-back while the maintainer is present; the matrix checks run afterwards
  without them.

## Per platform

- **Android emulator with Play services** (google_apis image, Settings > Accounts): Google's "Verify it's you" does not
  offer the authenticator; choose "use another phone or computer" and have the maintainer approve at
  https://g.co/verifyaccount in a browser signed in to the test account. Relayed TOTP codes expire before they arrive. Keep
  the AVD with the account on the device for reuse (AVDs live in the shared `~/.android/avd`); revoking AndBible's grant removes
  only the app's access, not the device account.
- **Android debug build Drive access:** `~/.android` is shared by all and-bible containers, so every container has the same
  debug key (SHA-1 `C2:2C:DE:5F:CC:79:25:AC:B5:2F:A1:66:A5:ED:67:38:0B:93:98:4C`); an Android OAuth client for
  `net.bible.android.activity.debug` with that SHA-1 is registered. Do not swap keystores.
- **Android without Play services (F-Droid style browser sign-in)**, App Link redirect
  `https://read.andbible.org/oauth2/drive`: use an AVD without GMS/Play (kept in `.local/google-drive/avd/`). The debug app
  logs the auth URL; `scripts/google-test-signin.sh authorize '<url>' --replay none --redirect-prefix https://read.andbible.org/oauth2/drive`
  prints the captured redirect on **stderr**; deliver it with `adb shell am start -a VIEW -d '<redirect>' <pkg>`. Debug
  packages are not App-Link verified, so the device's Chrome never hands the redirect over by itself.
- **Linux desktop / Windows VM** (loopback redirect): send the auth URL to the maintainer (through the orchestrator); they open it
  in their own signed-in browser, allow access and paste back the failed `http://127.0.0.1:<port>/?state=...&code=...` URL;
  replay it inside the container or VM within the 5-minute window (`authorize ... --replay local|windows-vm`). No extra
  verification was asked.
- **iOS simulator** (ASWebAuthenticationSession on the Mac): the password alone was enough.

## Traps

- A fresh Android Drive sign-in must be tested with an app restart: the `AuthorizationClient` grant names no account (see
  `toGoogleSignInAccount()` returning null; the account is looked up via Drive `about.get`, stored as `cloud_sync_last_account`).
- Screenshot-heavy runs: crop images or hand them to short subagents, and checkpoint so the orchestrator can restart the
  agent in a fresh session.
