# Cloud Sync

*AndBible* can synchronize your bookmarks, notes, labels, study pads, and workspaces
across multiple devices using Google Drive, iCloud Drive, Nextcloud or your own WebDAV server.
Which backends are offered depends on the platform; see [Platform differences](platform_differences.md).

Sync is automatic — once set up, changes are synchronized when you open the app,
every few minutes while it is open, and when you leave or exit it (see
[How Sync Works](#how-sync-works)).

On desktop, the sync when you close AndBible sends only your database changes (bookmarks, workspaces and so on);
documents are synchronized while the app is open. If syncing takes longer when you close AndBible, a status screen appears.
Choose **Quit now** to stop waiting and close; changes not yet sent will need to sync later.

To start a sync yourself, open the top-right three-dot menu and choose **Sync now**.
The command is available once at least one data category or document sync is enabled,
and is disabled while a sync is running. Document transfers still follow your automatic
transfer settings. On Android, an unavailable network shows a short message instead.

On iOS, sync errors and recovery notices appear as in-app messages. If a message
asks you to update AndBible to keep syncing, update the app before trying again.
Errors raised during startup remain queued until the app can display them.

## Requirements

- Android 6.0 or newer, iOS or iPadOS 16 or newer, Windows or Linux
- A Google account (for Google Drive sync), an iCloud account (for iCloud Drive sync on iPhone, iPad and Mac), a Nextcloud server, or a WebDAV server
- Internet connection

## Setting Up Sync

1. Open the top left main menu (☰).
2. Under *Administration*, tap `Device synchronization`. The screen has the sections `Info & general settings` and `Synchronization categories`.
3. Choose your backend in the `Synchronization Backend` row: **Google Drive** (the default on every platform where it is offered; an existing choice is kept), **iCloud Drive** (iPhone, iPad and Mac), **Nextcloud** or **WebDAV**. The row is greyed out while you are signed in; tap `Sign Out` to change the backend.
    - Google Drive is also offered on iPhone, iPad, Mac, Windows and Linux.
    - Windows and Linux: signing in to Google Drive opens your system browser, where you choose your Google account and allow *AndBible* to use its own app folder. Return to *AndBible* when the browser page says you are done.
    - iPhone, iPad and Mac: a Google sign-in sheet opens inside the app.
    - Android: Google Drive normally uses the Google account of your device. In the F-Droid build, and on devices without Google Play services (for example GrapheneOS without sandboxed Google Play, or /e/OS), signing in opens your browser instead: choose your Google account, allow *AndBible* to use its own app folder, and the browser returns you to *AndBible*. Once you have signed in this way, *AndBible* keeps using the browser sign-in on that device.
4. Switch on the data categories you want to sync (see [What Gets Synced](#what-gets-synced)). The switches only mark your changes: an **Apply** bar appears at the bottom with the number of changes, **Discard** and **Apply**. Tap **Apply** to make them all at once. Applying the first category starts the sign-in to the backend. If you leave the screen with unapplied changes, *AndBible* asks whether to apply or discard them.

If a saved backend is unavailable on this platform (for example, after restoring an Android backup with Google Drive sync on Windows), synchronization is disabled. the `Device synchronization` screen explains that a supported backend needs to be chosen, and the sync switches show as off. No other backend is selected automatically, and neither manual nor background synchronization runs. The saved backend is kept unchanged until you choose a supported backend and configure synchronization for this device.

When you tap **Apply**, a *Checking the cloud…* dialog looks for data that your other devices have already synchronized (tap **Cancel** to stop; the categories you were turning on stay off). Then:

- Categories with **no sync data in the cloud** yet are uploaded from this device
    automatically, without a question.
- If **sync data already exists** for some categories (e.g. from another
    device), one dialog, *The cloud already has data*, lists those categories.
    Choose what to do for each of them; **Merge** is preselected:

    - **Merge** — combines this device and the cloud. Both are kept; where the
        same item was changed on both sides, the newer change is kept. This
        device’s data is also sent to your other devices. If anything goes wrong,
        this device’s data is restored as it was and sync stays off for that
        category. If changes from another device are missing on the server, see
        [Missing Changes from Another Device](#missing-changes-from-another-device).
        If the app is closed in the middle of a merge, the data is restored when
        you next open the app. *AndBible* tells you about it, and if it had to set
        some data aside, names the [auto-backup](backup_restore.md) where it is.
    - **Copy from cloud** — replaces this device’s data with the cloud data.
    - **Copy to cloud** — replaces the cloud’s data with this device’s data.
    - **Don’t sync** — leaves the category off.

    Tap **Next** for a summary, *Start synchronization?*, that lists what will
    happen to each category. If anything is replaced, the summary warns that
    replaced data cannot be recovered and the button reads **Replace and sync**;
    otherwise it reads **Start sync**. **Back** returns to the choices and
    **Cancel** turns the categories you were enabling off again.

The same dialog appears at a later sync if *AndBible* finds that the cloud data
was reset. Background syncs never show it: they wait until you open the app.

The **Documents** switch uses the same **Apply** and **Discard** step, both when
turning it on and when turning it off. When enabling documents, **Apply** first
shows a preview of the document transfers; confirm it to continue applying your
changes. Cancelling that preview leaves document sync and the data categories you
were turning on disabled. See [Document Sync](document_sync.md).

### Setting Up Nextcloud

If using Nextcloud instead of Google Drive:

1. In `Device synchronization`, change the `Synchronization Backend` to **Nextcloud**.
2. Enter your Nextcloud `Server URL` (for example `https://cloud.example.com`; `https://` is added if you leave it out), `User name` and `Password`.
3. Optionally specify a `Sync folder path` on the server (the parent folder for sync data; empty means the root).
4. Switch on the data categories you want to sync and tap **Apply**.

When you open a text setting such as the server address, username or password,
its editor is ready for typing without an extra tap or click. On touch devices,
the on-screen keyboard opens automatically.

Nextcloud and WebDAV server addresses work with or without a trailing `/`.
AndBible removes trailing slashes and surrounding whitespace when saving the
address, and also handles trailing slashes in previously saved addresses.

Nextcloud and WebDAV servers require a secure `https://` address on every
platform (Android, iOS and desktop). Plain `http://` is not accepted, not even
for a server on your local network. AndBible refuses an `http://` address both
when you save it and when it signs in. If you saved an `http://` address
earlier, sync does not start and AndBible tells you the address must be
`https://`. The saved address is kept, so you can edit it and add the `s`
(or set up HTTPS on your server).

### Setting Up WebDAV

WebDAV lets you synchronize with your own server, a NAS, or any server that
supports WebDAV (RFC 4918), without needing an account with a third-party cloud
service.

1. In `Device synchronization`, change the `Synchronization Backend` to **WebDAV**.
2. Enter the `Server URL` (`https://` is added if you leave it out), `User name` and `Password`.
3. Optionally specify a `Sync folder path`, a subfolder on the server under
    which *AndBible* stores its data. It is created if it does not exist.
4. Switch on the data categories you want to sync and tap **Apply**.

Typical server addresses:

| Server | Address |
| --- | --- |
| Nextcloud / ownCloud | `https://HOST/remote.php/dav/files/USERNAME/` |
| Synology NAS | `https://NAS:5006/` |
| Apache / nginx | `https://HOST/dav/` |
| rclone (`rclone serve webdav`) | `https://HOST:PORT/` |
| Koofr | `https://app.koofr.net/dav/Koofr/` |

!!! note

    Only secure `https://` addresses are accepted; an `http://` address is
    rejected. Sign-in uses your username and password (the server chooses Basic
    or Digest authentication automatically).

#### Self-signed certificates

If the server's certificate is not trusted by your device (for example a
self-signed certificate on a home server), *AndBible* shows an
**Untrusted server certificate** dialog with the host, subject, issuer,
validity period, and the SHA-256 fingerprint of the certificate. Compare the
fingerprint with the one on your server, and choose **Trust this certificate**
only if they match.

- The trust is remembered for that server address only. Certificates you have
    installed on the phone as extra certificate authorities are not used. (On
    Android 6, certificates you installed on the phone may still be accepted by the
    system; Android excludes them only from Android 7 onwards.)
- If the server's certificate changes later, sync pauses with a message. The
    prompt to confirm the new fingerprint appears the next time *AndBible* is opened
    or syncs in the foreground.
- Whenever a certificate is trusted for the WebDAV provider, the `Device synchronization` screen shows a
    **Server certificate** row where you can forget the trusted certificate. The
    row is disabled while you are signed in.

!!! tip

    The first syncs with some servers can take a little longer, until *AndBible*
    has learned how the server reports folder changes.

### iOS background refresh

On iOS, background refresh uses saved credentials and previously trusted
certificates only. A new certificate must be confirmed in the foreground; the
confirmation shows its host, subject, issuer, validity dates, and SHA-256
fingerprint. Trusting it does not disable certificate checks for other servers.
Complete the first synchronization in the foreground, including any question
about restoring cloud data or creating a new synchronization folder.

After a device restart, background refresh waits until protected data becomes
available after the first unlock. A skipped or failed refresh requests another
opportunity, but iOS decides when background work can actually run.

## What Gets Synced

Each category has its own toggle in `Device synchronization` and can be turned on or off
independently.

**Bookmarks** (toggle: Bookmarks)
:   Bookmarks, highlights, notes, labels, and study pads — for both Bible
    and non-Bible documents.

**Workspaces** (toggle: Workspaces)
:   Workspace configurations, window layouts, and current document positions.

**Reading Plans** (toggle: Reading Plans)
:   Your reading plans and their progress (which readings you have completed).

**My Documents** (toggle: My Documents)
:   Your personal documents and their content. See [My Documents](my_documents.md).

**AI Settings** (toggle: AI Settings)
:   Custom AI prompts and provider configurations (provider type, model,
    endpoint) and usage and cost statistics. API keys and the AI cache are **not** synced – you need
    to enter your API key on each device separately. See [AI Bible Study Assistant](ai.md) for details.

**Reading Progress** (toggle: Reading Progress)
:   Memorized verses and your chapter reading records. See
    [Reading Progress](reading_progress.md) and [Memorize](memorize.md).

**Documents** (toggle: Documents)
:   Installed documents can be synced
    as a separate category. Unlike the categories above (which sync small data
    records), this copies whole document files. See [Document Sync](document_sync.md) for
    details.

**Not synced:**
:   App settings, preferences, AI API keys, and AI cache are not synced.

## How Sync Works

- Sync runs when the app is opened or brought back to the foreground, then
    every 5 minutes while it stays open and the device is online. Each of these
    syncs also fetches the changes made on your other devices.
- Sync also runs when you leave or quit the app, and (on Android, iPhone, iPad and
    Mac) when the network comes back after being offline.
- On Android, turning the screen off also starts a sync when synchronization is
    enabled and you are signed in. A synchronization notification stays visible
    while it finishes; no notification appears when these conditions are not met.
    If the device has no network at that moment, the sync waits a few seconds for
    it to come back (the notification shows meanwhile); if it stays offline,
    nothing is synced and no error is shown, and the sync runs the next time you
    open the app. Set up and sign in to your cloud
    account while the app is open; leaving the app never opens a sign-in prompt.
    Your workspace is saved locally even when sync is disabled or you are offline.
- These automatic syncs sign in silently: they do not open the Google sign-in
    or consent screen, and a failed sign-in shows no error dialog. (On Android, a
    WebDAV server whose certificate you have not trusted yet can still ask you to
    trust it. On iPhone, iPad, Mac and desktop such a server is skipped until you
    choose **Sync now** and trust it.) If the sign-in needs you (for example to
    choose or allow a Google account, when the Google account can no longer be
    used, or when the WebDAV or Nextcloud password is wrong), one sync error says so.
    It is shown once while the problem lasts (again after the app is restarted), not on every automatic
    sync; a sign-in error you already saw after **Sync now** is not repeated either.
    Changing the server, user name, password or folder, or choosing another backend,
    lets the next sync report a sign-in that still fails. On Android it is a
    notification: tap it to open the sync settings and sign in again. Elsewhere,
    open the sync settings yourself, or choose **Sync now**.
- On iPhone, iPad and Mac, iOS can also give *AndBible* time to sync in the
    background; see [iOS background refresh](#ios-background-refresh).
- See [Platform differences](platform_differences.md#sync) for the differences between platforms.
- Only changes since the last sync are uploaded — not the entire database each time.
- If this device's changes cannot be uploaded (for example, when the WebDAV or
    Nextcloud server is out of storage space; an error message tells you so), the sync
    still fetches the changes made on your other devices; your changes stay on
    this device and are uploaded by a later sync. If the server keeps refusing
    the upload for another reason, a sync error says so after a few syncs.
- If two devices change the same item, the most recent change wins automatically
    (based on timestamps).

## Multi-Device Usage {#multi-device-usage}

Each device is identified separately. When multiple devices are synced:

- Changes from all devices are merged automatically.
- If the same bookmark or workspace is modified on two devices between syncs,
    the last change (by timestamp) takes precedence.
- There is no manual conflict resolution — the process is fully automatic.

One exception: if sync brings a newer text of a note or StudyPad entry while you are writing it,
your text does not replace it. *AndBible* keeps yours in a document of My Documents
named *Unsaved pages* and tells you; copy it from there to where you want it.

If another device replaces the cloud data (**Copy to cloud**), each of your
other devices asks what to do the next time it syncs while the app is open:
**Merge**, **Copy from cloud**, **Copy to cloud** or **Don’t sync**. Until you
answer, the data on that device is left as it is. Sync that runs in the
background never answers this question for you. If you tap outside the
question, nothing is decided and it is asked again at the next sync; only
**Don’t sync** turns sync off for a category.

If a device finds the cloud data half-written (another device is still
copying its data to the cloud, or that copy was interrupted), or finds that
the cloud data it synced with is gone, it waits and looks again at the next
sync. It tells you once, in the background, that sync of that data is
waiting. To decide what to do yourself (for example, to replace an
interrupted copy with **Copy to cloud**), choose **Sync now**.

## Sharing Data Between Android and iOS

All release versions of *AndBible* use the same synced data: the Android app
from the Play Store, F-Droid, GitHub, and the other stores, the discrete
(calculator) version, the Accrescent version, and the iOS app. The shared
folder applies to every sync backend: Nextcloud, WebDAV, and Google Drive.
Google Drive is also offered on iPhone, iPad, Mac, Windows and Linux, so signing in with the same Google account shares the data with Android. iCloud Drive is available only on iPhone, iPad and Mac; see [Platform differences](platform_differences.md).

If you already use sync on the **standard Android** version, nothing changes
when you update: sync keeps working as before.

If you use the **discrete**, **Accrescent**, or **iOS** version, sync moves to
the shared folder once after you update:

1. Your enabled data categories stay on. The next time sync runs, each of them
    moves to the shared folder automatically. You do not need to enable them
    again, unless you cancel the question in step 2.
2. If the shared folder already contains data, for example from your Android
    device, the app asks what to do, as described in
    [Setting Up Sync](#setting-up-sync): **Merge**, **Copy from cloud**,
    **Copy to cloud** or **Don’t sync**.
    Be careful with **Copy to cloud**: it replaces the data in
    the shared folder, including the data your other devices (for example the
    standard Android app) have synced there.
3. If the shared folder is empty, a new one is created from the data on this
    device.

The old folders on the server are left as they are. *AndBible* does not delete
them, but it no longer reads or writes them, so you can remove them yourself
when you no longer need them. Their names start with the app id of the version
that used them:

- Discrete: `com.app.calculator-sync-…`
- Accrescent: `org.andbible.andbible-sync-…`
- iOS: `org.andbible.ios-sync-…`

The shared folders are named `net.bible.android.activity-sync-…`.

!!! note

    Test builds with a suffixed application id (for example, a debug build)
    sync to their own separate folder and do not share data with the regular
    release versions.

## Missing Changes from Another Device

Each device uploads its changes as numbered files, and every device applies
another device's files in their number order. Rarely, a file is missing on
the server (for example, after the server's data was restored from a backup or
partly copied). Then the changes in the missing file, and the later ones from
the same device, cannot be applied safely, because later changes can build on
earlier ones.

While a file is missing, *AndBible* pauses all incoming changes of that data
category, from all your devices: a change from another device may build on one
in the missing file, and applied too early it could be lost. Your changes on
this device are still uploaded. A sync message names the data category, for
example *Sync of Workspaces and Windows is paused: changes from another device
are missing on the server.* If the missing file shows up again (for example,
because the other device was still uploading), the gap closes by itself and
everything that waited is applied.

If the file will not come back, you can go on without it:

1. Open `Device synchronization`. A row *Missing changes: …* is shown at the
    top of the `Synchronize` section for each affected category.
2. Tap it and confirm *Skip the missing changes in “…”?* with `Skip`.

The missing changes from that device then never arrive on this device, and
later changes from that device that depend on them may be dropped (for
example, a bookmark's label that was created in the missing file). Everything
that waited, from all devices, is then applied. The choice affects only this
device: each of your other devices shows the same row and must decide for
itself. *AndBible* never skips missing changes without your confirmation. If
the missing changes have changed in the meantime (for example, another file
went missing), nothing is skipped and you are told so; look at the row again.

When you set up sync on a device with **Copy from cloud** and changes are
missing, *AndBible* asks right away whether to skip them; otherwise the device
shows the cloud's data without any of the waiting changes until the gap closes
or you skip it.

### When Copy from cloud is not finished {#unfinished-copy}

**Copy from cloud** can stop part-way, for example when the connection breaks or
changes are missing. The next complete sync finishes it. Until then a reading
plan may show an old day or day 1. If you mark a day done, start or reset a
plan, or change its start date or current day, *AndBible* asks first:

- **Cancel** keeps the progress of your other devices and changes nothing here.
  *AndBible* asks again the next time you change the plan.
- **Continue anyway** uses this device's progress on all of your devices.
  *AndBible* does not ask again about that plan. After a reset, the plan or some
  old reading ticks can come back when the rest of the copy arrives: reset the
  plan again after the copy is complete.

You can still tick single readings without being asked, but the rest of the copy
can replace those ticks.

A document of My Documents may also be missing until then, although it is still
listed. You cannot add pages to it yet, and *AndBible* tells you so. If you were
writing a page during the copy, and the page is not on the device after it or has
another text there, your text is kept in a document named *Unsaved pages*; copy
it from there to the right page when sync has finished.

Pages that came with the copy may show older text until then. If you edit such a
page, the page does not change: your text is kept in *Unsaved pages* too, so that
it does not replace later text from your other devices. Pages you add on this device
after the copy are saved as usual. The pages can be edited again when a sync has finished
the copy, or you skip the missing changes, or sign out.

A note or StudyPad text you write is also kept in *Unsaved pages* when its bookmark
or StudyPad entry is not on the device, or when [a text from another device arrived
there](#multi-device-usage) while you were writing. Otherwise a note or StudyPad text
that is on the device is saved as usual and can replace later text from your other devices, so wait
for the sync before you edit it. You cannot add an entry to a StudyPad that
has not arrived yet, and *AndBible* tells you so.

**Merge** cannot use the cloud's data while changes are missing: this device's
older data could otherwise overwrite newer changes on all your devices.
*AndBible* puts this device's data back as it was and asks whether to skip
the missing changes and merge. If you cancel, sync stays off for that
category; you can turn it on again later and merge, or choose **Copy from
cloud** instead, which replaces this device's own data with the cloud's.

## Resetting Sync

To disconnect from cloud sync:

1. Open `Device synchronization`.
2. Tap `Sign Out`.
3. Confirm *Sign out and reset synchronization?*.

This signs out, disables synchronization, and resets related settings. Your
local data is kept intact. You can set up sync again at any time.

## Tips

### Compacting Cloud Storage

Over time, the sync data in the cloud can grow as incremental change patches
accumulate. To compact the cloud storage:

1. Make a [backup](backup_restore.md) first, just in case.
2. On one device, open `Device synchronization` and tap `Sign Out`.
3. Set up sync again and choose **Copy to cloud**. This
    replaces the accumulated patches in the cloud with a clean snapshot.
4. On your other devices, sync will detect that the cloud data has changed.
    When prompted, choose **Copy from cloud** to restore from the
    clean snapshot.

## Privacy and Security

- **Google Drive:** *AndBible* uses the app-specific `AppData` folder on Google
    Drive (also on iOS, Windows and Linux). It cannot access any other files on your Drive, and other apps cannot
    access *AndBible*’s sync data.
- **Data sent:** Only your bookmarks, labels, notes, study pads, workspaces,
    and window configurations are uploaded — no personal information beyond what
    you explicitly create in the app.
- **Credentials:** Authentication credentials are stored only on the device
    and are never included in backups.

!!! note

    *AndBible* developers are not responsible for any data loss or damage that may
    occur during the synchronization process. Regular [backups](backup_restore.md)
    are recommended.
