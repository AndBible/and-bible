<!-- if beta -->
# Release 6.0 (beta) {#release-6-0}

Public beta since **7 November 2026**. Release date of the final version: **19 December 2026**.

!!! note "Public beta"
    AndBible 6.0 is in public beta: it is ready for everyday use, but expect some rough edges.
    Please report what you find, as described in [Support](../support.md#reporting-issues).
<!-- else -->
# Release 6.0 {#release-6-0}

Release Date: **19 December 2026**
<!-- end -->

AndBible 6.0 is one app for seven kinds of device: Android phones and tablets, iPhone, iPad, Mac,
Windows and Linux. It has a new interface, written once and shared by all of them. Your Bible
text, bookmarks, notes and StudyPads work the same way everywhere.

## Where to get it

<!-- if beta -->
- **Android:** the [beta programme on Google Play]({{ play_beta }}), or the APK from the newest
    *Beta release* on the [GitHub releases page]({{ beta_release }}). See [Android](../getting_started.md#android).
<!-- if testflight -->
- **iPhone and iPad:** the [TestFlight public beta]({{ testflight }}). See [iPhone and iPad](../getting_started.md#iphone-and-ipad).
- **Mac:** the same TestFlight beta, on a Mac with Apple Silicon. See [Mac](../getting_started.md#mac).
<!-- else -->
- **iPhone, iPad and Mac:** coming soon as a TestFlight public beta. Until then the App Store has
    the current version. See [iPhone and iPad](../getting_started.md#iphone-and-ipad) and [Mac](../getting_started.md#mac).
<!-- end -->
- **Windows:** the [Microsoft Store](https://apps.microsoft.com/detail/9MZ52K1LQRBZ). See [Windows](../getting_started.md#windows).
- **Linux:** a `.deb` package or an AppImage from the newest *Beta release* on the [GitHub releases page]({{ beta_release }}). See [Linux](../getting_started.md#linux).
<!-- else -->
- **Android:** Google Play, F-Droid, Amazon or Obtainium. See [Android](../getting_started.md#android).
- **iPhone and iPad:** the App Store. See [iPhone and iPad](../getting_started.md#iphone-and-ipad).
- **Mac:** the same App Store listing, on a Mac with Apple Silicon. See [Mac](../getting_started.md#mac).
- **Windows:** the [Microsoft Store](https://apps.microsoft.com/detail/9MZ52K1LQRBZ). See [Windows](../getting_started.md#windows).
- **Linux:** a `.deb` package or an AppImage from the GitHub releases page. See [Linux](../getting_started.md#linux).
<!-- end -->

Some features depend on the platform, for example which sync services are available.
See [Platform differences](../platform_differences.md).

## Major new features and improvements

- **Every platform:** AndBible now runs on iPhone, iPad, Mac, Windows and Linux as well as Android.
- **New interface:** all screens are rebuilt with Compose Multiplatform and shared between the platforms.
- **Sync between platforms:** Nextcloud and WebDAV sync work on every platform. Google Drive works on every platform, and iCloud Drive is
    available on iPhone, iPad and Mac.
    See [Cloud synchronization](../cloud_sync.md).
- **Sync now:** start a synchronization yourself from the overflow menu of the reading view.
- **Background activity:** syncing, downloads, search indexing and AI agent runs show in an
    activity list in the menu. See [Navigation](../navigation.md#background-activity).
- **Notifications:** finished or failed background work is reported with a notification on iPhone,
    iPad and Mac, Windows (toast with progress) and Linux. See [Platform differences](../platform_differences.md).
- **Search:** start a search right from the title bar of the reading view; the results open in a
    sheet on top of the Bible text, so you keep your place. See [Search](../search.md).
- **Settings search:** the app settings and text display settings have a search field, so the
    setting you want is easier to find.
- **Links in the text:** on iOS and desktop, AndBible asks before opening an external link you tapped.
- **Reading plans** are included in synchronization.
- **Home-screen widgets:** on Android the Speak widgets are redesigned and a new Verse widget shows a verse every
    day; iPhone and iPad have the Speak, Listening list and Verse widgets, and iPhone adds Lock Screen widgets. See
    [Home-screen widgets](../platform_differences.md#speak-widgets).
- **Windows and Linux:** the desktop app uses WebView2 on Windows and Chromium (KCEF) on Linux,
    and installs from the Microsoft Store on Windows and as a `.deb` package or AppImage on Linux. See [Windows and Linux](../desktop.md).

Many more bug fixes, features and improvements.

## Upgrading on iPhone, iPad and Mac

AndBible 6.0 replaces the earlier iOS app in place, so your Bible modules, bookmarks, notes, StudyPads, workspaces and
settings come with you. Two things differ from the previous app.

- **Sync moves from CloudKit to iCloud Drive.** Data stored in CloudKit is **not migrated**. If iCloud sync was on, the
    first start shows a one-time notice: turn sync on again in Settings → Sync. The device keeps what it had;
    changes from your other devices arrive once sync is set up again. Before updating, let your devices finish
    syncing, or make a backup, so that no change is left only in CloudKit. To free the old iCloud data afterwards, use
    Settings → your name → iCloud → Manage Storage → AndBible. See [Cloud synchronization](../cloud_sync.md).
- **Some features of the previous app are not available yet:**
    [Cmd keyboard shortcuts](https://github.com/AndBible/and-bible/issues/3989),
    [links that open the Bible in AndBible and multiple windows on iPad](https://github.com/AndBible/and-bible/issues/3990),
    and [verified installation of MySword, MyBible and e-Sword modules](https://github.com/AndBible/and-bible/issues/3991).
    They are planned for later updates.

## Updating from 5.x

Make a [backup](../backup_restore.md) before you update.

- **Discrete, Accrescent and iOS versions:** sync moves to the shared folder once after the update.
    See [Cloud synchronization](../cloud_sync.md).
- **iPhone, iPad and Mac:** see [Upgrading on iPhone, iPad and Mac](#upgrading-on-iphone-ipad-and-mac) above.
