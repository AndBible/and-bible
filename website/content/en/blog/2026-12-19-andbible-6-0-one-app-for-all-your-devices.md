---
title: 'AndBible 6.0: one app for all your devices'
date: '2026-12-19'
slug: andbible-6-0-one-app-for-all-your-devices
summary: AndBible 6.0 is released. One app for Android, iPhone, iPad, Mac, Windows and Linux, with a new shared interface, sync between all your devices and an AI study assistant. What is new, what to know before you update, and thank you to everyone who helped.
categories:
- New features
image: blog/2026/12/andbible-6-0-all-devices.webp
image_alt: 'AndBible 6.0 on a laptop, a tablet and a phone: Bible study on all your devices'
tags:
- news
- ios
- desktop
---

**AndBible 6.0 is released.** It is the biggest step in the history of the app, and we are
glad to share it with you in time for Christmas.

## What 6.0 is

AndBible started as an Android app. With 6.0 it is **one app for six kinds of device**:
Android phones and tablets, iPhone, iPad, Mac, Windows and Linux.

- **A new interface, written once.** Every screen has been rebuilt with Compose Multiplatform,
  and the same code now runs on all platforms. Your Bible text, bookmarks, notes and
  StudyPads work the same way everywhere.
- **iPhone, iPad and Mac.** The iOS app is built on the same shared code as Android. On a Mac
  it is the iPad app, on any Mac with Apple Silicon (Intel Macs are not supported).
- **Windows and Linux.** The desktop app installs from the Microsoft Store, as an MSI, as a
  `.deb` package or as an AppImage. See [Windows and Linux](/docs/desktop/).
- **Sync between your devices.** Google Drive, Nextcloud and WebDAV work on every platform,
  and iCloud Drive on iPhone, iPad and Mac. See [Cloud synchronization](/docs/cloud_sync/).
- **AI study assistant.** Translate, explain, summarize and annotate Bible text, or do a word
  study, with the AI provider of your choice and your own API key. The text you select is sent
  to that provider, so please read [the AI page](/docs/ai/) first.
- **And more:** search from the title bar, reading plans in sync, home-screen widgets and
  many bug fixes.

The complete list is on the [Release 6.0](/docs/releases/release_6_0/) page.

## Before you update

**Back up first.** Whatever platform you are on, make a backup before updating, as described in
[Backup and restore](/docs/backup_restore/). It takes a minute, and then you can always go back.

**iPhone, iPad and Mac: iCloud sync moves from CloudKit to iCloud Drive.** If you use iCloud
sync in the current App Store version, note that in 6.0 it stores its data as files in
iCloud Drive instead of in CloudKit. The data in CloudKit is **not** migrated: after the update
the app shows a one-time notice and asks you to switch sync on again. Before updating, let your
devices finish syncing, or make a backup, so that no change is left only in CloudKit. After the
update, set sync up again under *Administration* > *Device synchronization*. A few features of the
previous iOS app, such as Cmd keyboard shortcuts and multiple windows on iPad, are not back yet.
See [Cloud synchronization](/docs/cloud_sync/) and the [Release 6.0](/docs/releases/release_6_0/)
page.

**Sync on other platforms.** This concerns Google Drive, Nextcloud and WebDAV sync; iCloud is
described above. If you already use sync on standard Android, nothing changes. If you use the discrete, Accrescent or iOS version, sync moves to the shared folder once after you
update; the app asks what to do if that folder already has data. The details are in
[Cloud synchronization](/docs/cloud_sync/).

## Where to get it

- **Android:** [Google Play](https://play.google.com/store/apps/details?id=net.bible.android.activity),
  [F-Droid](https://f-droid.org/packages/net.bible.android.activity/),
  [Amazon](https://www.amazon.com/Martin-Denham-And-Bible/dp/B004Z2KKYK), or the APK from our
  [GitHub releases page](https://github.com/AndBible/and-bible/releases/latest), which
  [Obtainium](https://obtainium.imranr.dev/) can keep up to date.
- **iPhone, iPad and Mac:** the [App Store](https://apps.apple.com/us/app/andbible-bible-study/id6774904527).
- **Windows:** the [Microsoft Store](https://apps.microsoft.com/detail/9MZ52K1LQRBZ), or the signed
  MSI installer from our [GitHub releases page](https://github.com/AndBible/and-bible/releases/latest).
- **Linux:** a `.deb` package or an AppImage from the
  [GitHub releases page](https://github.com/AndBible/and-bible/releases/latest).

[Getting started](/docs/getting_started/) walks you through the installation on each platform.

## Learn AndBible with the video series

We have made a video series for 6.0: "What's new" and a set of tutorials that take you from
installing the app to sync, search, StudyPads and more. Each docs page shows the matching video,
and you can find the whole series, in order, on the [tutorials page](/tutorials/). Videos from the
channel are in the [video catalog](/videos/).

## Thank you

AndBible 6.0 would not exist without the people around it.

**The beta testers**, on every platform, installed unfinished builds, reported what broke and
tested the fixes again and again. You found problems that we never would have.

**Our sponsors** have kept AndBible free, open source, without ads and without tracking. In 2026
I have been able to work on AndBible more than in any year before, and that is thanks to you. I
want to thank one sponsor in particular, who committed to the whole of 2026 with a significant
contribution: half a day of development every week. That commitment is a large part of why 6.0
could be built this year.

That agreement comes to an end with 2026, which leaves a gap in the funding for 2027. I look
ahead with confidence all the same: the whole project is in the Lord's hands, as it has always
been. If you would like to help AndBible keep going, please consider
[sponsoring it](https://shop.andbible.org), or becoming a monthly donor on
[GitHub Sponsors](https://github.com/sponsors/AndBible).

If you find something that is not right, please tell us: see
[Support](/docs/support/#reporting-issues). To talk with other users, join us on
[Telegram](https://t.me/andbible) or [Matrix](https://matrix.to/#/#andbible:matrix.org).

God bless, and merry Christmas,  
Tuomas Airaksinen  
Lead developer, AndBible Open Source Project
