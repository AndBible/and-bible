# Frequently Asked Questions

<span id="contents"></span><span id="id9"></span><span id="id10"></span><span id="id11"></span><span id="id12"></span><span id="id13"></span><span id="id14"></span><span id="id15"></span><span id="id16"></span><span id="id17"></span><span id="id18"></span><span id="id19"></span><span id="id20"></span>

- [I can’t find ESV any more in Downloads. What’s wrong?](#i-can-t-find-esv-any-more-in-downloads-what-s-wrong)
- [Please add module X to AndBible!](#please-add-module-x-to-andbible)
- [I found a text issue in a Bible / Commentary module](#i-found-a-text-issue-in-a-bible-commentary-module)
- [I have an older phone. Can I use AndBible?](#i-have-an-older-phone-can-i-use-andbible)
- [What happens if the reading pane's WebView renderer crashes?](#what-happens-if-the-reading-panes-webview-renderer-crashes)
- [How do I change the voice of the speech synthesis?](#how-do-i-change-the-voice-of-the-speech-synthesis)
- [Is there a version for iOS (iPhone / iPad)?](#is-there-a-version-for-ios-iphone-ipad)
- [Is there a version for Windows, Linux or Mac?](#is-there-a-version-for-windows-linux-or-mac)
- [How do I download more Bibles, commentaries, etc.?](#how-do-i-download-more-bibles-commentaries-etc)
- [How do I copy my notes and bookmarks to a new device?](#how-do-i-copy-my-notes-and-bookmarks-to-a-new-phone)
- [Where do the Bible translations come from?](#where-do-the-bible-translations-come-from)
- [How do I downgrade from 6.0 to 5.1?](#downgrade)
- [How do I downgrade from 5.0 to 4.0 (or 4.0 to 3.3)?](#how-do-i-downgrade-from-5-0-to-4-0-or-4-0-to-3-3)
- [How to get the paid NET module working?](#how-to-get-the-paid-net-module-working)
- [Is there a way I can support the project?](#is-there-a-way-i-can-support-the-project)

## I can’t find ESV any more in Downloads. What’s wrong? {#i-can-t-find-esv-any-more-in-downloads-what-s-wrong}

The publishers of the ESV have unfortunately decided it is no longer in their
interest to publish towards the SWORD platform (by Crosswire Bible Society)
which *AndBible* uses.

If you still have ESV on another device, you can transfer it by backing up the
module and restoring on the new device. See [Backup and Restore](backup_restore.md) for details.

## Please add module X to AndBible!

Modules in *AndBible* are provided via the JSword engine, which uses SWORD modules
from [Crosswire](https://crosswire.org) and several other freely available
module repositories. You should primarily make your requests to the Crosswire
modules team.

You can contact them via their
[email list](https://www.crosswire.org/mailman/listinfo/sword-devel)
or their other [contact methods](http://crosswire.org/contact/).
See also their [FAQ](https://wiki.crosswire.org/EnduserFAQ) and their
[instructions on contacting copyright holders](https://wiki.crosswire.org/Copyright).

If the text is not copyrighted (i.e. it is public domain), there may be a
shortcut to get it into *AndBible* quickly. In that case, please
[contact us](mailto:help.andbible%40gmail.com).

If you know that a module is available in MySword or MyBible applications, it
may be possible to install it in *AndBible* too — see [Documents](documents.md) for details
on third-party module format support.

## I found a text issue in a Bible / Commentary module

*AndBible* developers don’t fix module issues. Modules used by *AndBible* are provided
primarily via the JSword engine which uses SWORD modules made by multiple
providers. You can determine who provides the module from the Download Documents
list. If you have an issue we encourage you to contact them directly.

- **Crosswire:** Use their [issue tracker](https://tracker.crosswire.org/projects/MOD/).
    You can also get in touch with them via their
    [email list](https://www.crosswire.org/mailman/listinfo/sword-devel)
    or other [contact methods](http://crosswire.org/contact/).
- **eBible:** Submit a message through their
    [online form](https://ebible.org/cgi-bin/contact.cgi).
- **AndBible/AndBible Extra:** Raise an issue on our
    [GitHub issues page](https://github.com/AndBible/and-bible/issues).

## I have an older phone. Can I use AndBible?

The current version of *AndBible* requires Android 6.0 (Marshmallow) or newer.
On other platforms it needs iOS or iPadOS 16 or newer (on a Mac, Apple Silicon), 64-bit Windows (x64)
or 64-bit Linux (x86_64).
If you have an older Android device, you can download older versions:

| Android Version | AndBible Version | Download |
| --- | --- | --- |
| 2.3 (Gingerbread)+ | 2.9.5 (unsupported) | [Download](https://github.com/AndBible/and-bible/releases/tag/build-02.09.05) |
| 4.4 (KitKat)+ | 3.2.343 (unsupported) | [Download](https://github.com/AndBible/and-bible/releases/tag/v3.2.343) |
| 5.0 (Lollipop)+ | 4.0.687 | [Download](https://github.com/AndBible/and-bible/releases/tag/production-687) |
<!-- if beta -->
| 6.0 (Marshmallow)+ | Latest | [Download](https://github.com/AndBible/and-bible/releases/latest) ([6.0 beta]({{ beta_release }})) |
<!-- else -->
| 6.0 (Marshmallow)+ | Latest | [Download](https://github.com/AndBible/and-bible/releases/latest) |
<!-- end -->

## What happens if the reading pane's WebView renderer crashes?

On Android, the reading pane uses a WebView to display document text. If its
renderer crashes or Android stops it to free memory, AndBible recreates the
affected WebView and reloads the window's current document and reading position.
You do not need to restart the app.

## How do I change the voice of the speech synthesis?

How the voice is changed varies between different TTS engines.

If you are using Google Text-to-Speech Engine (which you can install from
[Google Play](https://play.google.com/store/apps/details?id=com.google.android.tts)),
you can change the voice as follows: go to your device’s system TTS settings,
tap the Settings icon, then “Install voice data”, select your language, and
choose a voice.

See also the [Speak](speak.md) page for more about the Text-to-Speech feature.

## Is there a version for iOS (iPhone / iPad)?

Yes! *AndBible* is in the
[App Store](https://apps.apple.com/us/app/andbible-bible-study/id6774904527)
for iPhone, iPad and Apple Silicon Macs. See [Platform differences](platform_differences.md)
for what works differently from Android.

<!-- if testflight -->
The new AndBible 6.0 is in public beta on iPhone, iPad and Mac through
[TestFlight]({{ testflight }}); see [Getting started](getting_started.md#iphone-and-ipad).
<!-- end -->
<!-- if beta -->
<!-- if not testflight -->
The new AndBible 6.0, shared with Android, Windows and Linux, is coming to iPhone, iPad and Mac
soon as a public beta through TestFlight.
<!-- end -->
<!-- end -->

## Is there a version for Windows, Linux or Mac?

Yes! AndBible 6.0 is shared by Android, iPhone and iPad, Mac (Apple Silicon), Windows (64-bit, x64)
and Linux (64-bit, x86_64). See [AndBible on Windows and Linux](desktop.md) for the desktop app,
and [Getting started](getting_started.md#windows) for installation on
[Windows](getting_started.md#windows), [Linux](getting_started.md#linux) and
[Mac](getting_started.md#mac). On a Mac there is no separate desktop build: install the iPad app from
the [App Store](https://apps.apple.com/us/app/andbible-bible-study/id6774904527).

<!-- if beta -->
The Windows and Linux versions are new in AndBible 6.0, which is in public beta. On Windows, install it
from the [Microsoft Store](https://apps.microsoft.com/detail/9MZ52K1LQRBZ). On Linux, use the [Snap Store](https://snapcraft.io/andbible) (`--beta` channel) or the packages on the newest *Beta release* on the [GitHub releases page]({{ beta_release }}).
You can also install from AndBible's own [Flatpak repository](https://flatpak.andbible.org), or on Ubuntu and Debian from its
[apt repository](https://deb.andbible.org) (both offer stable releases only).
<!-- else -->
On Windows, install AndBible from the [Microsoft Store](https://apps.microsoft.com/detail/9MZ52K1LQRBZ).
On Linux, use the [Snap Store](https://snapcraft.io/andbible), AndBible's own
[Flatpak repository](https://flatpak.andbible.org), its [apt repository](https://deb.andbible.org) for
Ubuntu and Debian ([instructions](getting_started.md#linux)), or the packages on
[GitHub Releases](https://github.com/AndBible/and-bible/releases/latest).
<!-- end -->

You can share your notes and bookmarks between your devices with [Cloud Sync](cloud_sync.md).
Nextcloud, WebDAV and Google Drive work on every platform, and iCloud Drive on iPhone, iPad and
Mac.

## How do I download more Bibles, commentaries, etc.?

See [Documents](documents.md) for instructions on downloading and managing documents.

In short: from the top left main menu (☰), tap *Download documents*,
then search for and install the documents you need.

## How do I copy my notes and bookmarks to a new device? {#how-do-i-copy-my-notes-and-bookmarks-to-a-new-phone}

To keep your devices in sync continuously, set up [Cloud Sync](cloud_sync.md): your notes,
bookmarks, workspaces and other synced data are then kept up to date on every device that uses the same sync account.

Alternatively, back up on one device and restore on the other. See [Backup and Restore](backup_restore.md)
for detailed instructions.

## Where do the Bible translations come from?

All documents available in *AndBible* are either in the public domain or licensed
for distribution. They come from these sources:

- [Crosswire](https://crosswire.org)
- [IBT Russia](https://ibtrussia.org)
- [eBible](https://ebible.org)
- [STEPBible](https://public.modules.stepbible.org)
- [AndBible](https://andbible.github.io)

## How do I downgrade from 6.0 to 5.1? {#downgrade}

!!! warning

    **Do not uninstall the app yet.** Android does not let you install an older
    version over a newer one, so you do have to uninstall 6.0. But uninstalling
    deletes all your data in the app, including the automatic backup that you need.
    Save that backup outside the app first (steps 1–4).

When you opened version 6.0 for the first time, it made an automatic backup of your
data as it was in 5.1. Version 5.1 can restore that backup.
**Anything you added or changed after the update is not in it** and will be lost.

These steps are for Android.

1. In AndBible 6.0, go to `Main menu > Backup & Restore` and scroll down to `Auto-Backups`.
2. Find the backup with the date and time when you first opened version 6.0.
    It is labelled with the number of the first 6.0 version you had, for example *Before the update to v1300*.
    Older 6.0 versions show the same backup as *App v1300*, although the data in it is from before the update.
    If several backups have a number higher than 1117 (the last 5.1 version), take the oldest of them.
    If there is none, or its date does not match the update, do not uninstall; [ask us](support.md) first.
3. Tap its *Export* button (the disk icon) and choose *Phone storage*. Before you tap *Save*, change
    the file name to something you will recognise, for example `AndBible-before-6.0.abdb.zip`.
    The suggested name is the same as for an ordinary backup.
4. Open your phone's file manager and check that the file is there.
5. Bibles, commentaries and other documents are not in this backup. You can download them again
    later. To keep your own copies, for example of documents that you installed from a file, switch *Database* off
    and *Documents* on under *Backup & Restore* at the top of the same screen, tap *Backup to…* and save that file too.
6. Uninstall AndBible.
7. Download `andbible-production-1117.apk` from the
    [5.1 release page](https://github.com/AndBible/and-bible/releases/tag/production-1117)
    and open it to install it. You may need to allow installs from unknown sources.
    If your app looks like a calculator, download `calculator-production-1117.apk` instead.
8. Stop Google Play from updating the app again: open AndBible's page in the Google Play app,
    tap the three dots in the top corner and switch off *Enable auto update*. If you use another app store,
    check its auto-update settings.
9. Open AndBible 5.1. On the welcome screen, tap *Restore Database File* and select the file you
    saved in step 3. Tap *OK* to restore all sections, then tap *Restore* (not *Import*)
    and *OK* each time you are asked.
10. Get your documents back: tap *Quick Redownload* on the welcome screen to download the ones you had,
    or *Load Documents From Files* to load the file from step 5.

!!! note

    An ordinary backup that you make in 6.0 does not work for this. Version 5.1 leaves out its
    bookmarks, notes, labels and Study Pads, and does not tell you so.

If you used *Device synchronization* in 6.0, leave it off in 5.1 and [ask us](support.md) first:
the synchronized data is from the newer version.

Old versions get no fixes. If something in 6.0 made you want to go back,
please [tell us](support.md) so that we can fix it.

## How do I downgrade from 5.0 to 4.0 (or 4.0 to 3.3)? {#how-do-i-downgrade-from-5-0-to-4-0-or-4-0-to-3-3}

!!! warning

    **Do not uninstall the app yet.** Uninstalling will remove all data,
    including the automatic backup that was created during the upgrade.

1. Go to `Main menu > Backup & Restore`.
2. Under `Auto-Backups`, tap the *Export* button of an earlier backup file
    (files named `dbBackup-57-*.db` for the pre-5.0 backup, or
    `dbBackup-33-*.db` for the pre-4.0 backup). Back it up somewhere safe.
3. Optionally, also back up your documents.
4. Uninstall the app.
5. Install the earlier version:
    [4.0](https://github.com/AndBible/and-bible/releases/tag/production-687) or
    [3.3](https://github.com/AndBible/and-bible/releases/tag/production-400)
    from GitHub Releases. You may need to allow installs from unknown sources.
6. From `Main Menu > Backup & Restore`, switch on *Database* under *Restore or Import*, tap
    `Restore or Import from…` and select the backup file.

!!! note

    To prevent automatic updates, check your auto-update settings in Google Play
    or your app store. Using versions other than the latest is unsupported.

## How to get the paid NET module working?

1. Purchase “NET Bible Crosswire Bible Society Sword module (Premium Version)”
    at [bible.org](https://store.bible.org/store/product/108).
2. You will receive an email with a download link and an unlock code.
3. Download the SWORD module file from the linked page.
4. In *AndBible*, use `Backup & Restore`, switch on *Documents* under *Restore or Import*, then tap
    `Restore or Import from…` and select the downloaded file.
5. Go to `Choose Document` in the main menu. You will see the module with
    a red lock icon. Tap on it and enter the unlock code from your email.

After a successful unlock, AndBible saves the code on your device so it can
unlock the installed module again after you restart the app. Keep the email
with your code in case you need it when setting up another device.

## Is there a way I can support the project?

Yes! You can contribute with your skills (code, translations, documentation)
or sponsor development work at [shop.andbible.org](https://shop.andbible.org/).

See our [contribution guide](contribute.md) for ways you can help.
