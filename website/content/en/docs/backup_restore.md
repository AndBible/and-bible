# Backup and Restore

## Overview

The backup and restore function allows you to export your *AndBible* data so that
you can restore it on other devices and to preserve your data in
case of device failure. It is recommended to backup your database file
often. The database contains your notes, bookmarks, application settings,
reading plans, and other information.

## Damaged app databases

Before opening its databases, AndBible checks that each one can be read.
If SQLite reports corruption, AndBible closes that connection and checks again
with a new connection. A single failed check, a lock, or an I/O error does not
count as damage. Damage that shows only later while the databases are being
opened (for example in one table) is reported in the same way.

If a database holding your own data (bookmarks, notes, StudyPads, workspaces,
reading plans, My Documents, settings, AI settings, reading progress or
repositories) is damaged, AndBible does not open and shows the message
**AndBible can’t open some of your data**, which lists the damaged database
files. Filenames are displayed as text,
including any ampersands or angle brackets in their names. Nothing has been changed or
deleted at that point. You can choose:

- **Send Report**: send us an error report so that we can look for the cause.
- **Backup & Restore**: opens Backup & Restore without opening the databases.
  Make a backup of your files as they are, or restore a known-good backup.
  When you leave Backup & Restore, AndBible tries to start again; after a
  successful restore it opens normally, otherwise the message comes back.
- **Reset damaged data**: moves the damaged database and any remaining journal
  or lock files aside under a name containing `.corrupt-` and a timestamp, and
  starts that data empty. Your other data is not touched. The saved files stay
  on the device, but AndBible does not restore them automatically; restore a
  known-good backup to recover the data. If the damaged file cannot be moved,
  AndBible says so and changes nothing. If the message is about a restore that was
  cut off, the files of that restore are kept in the same way, and data that is
  still sound is left as it is.
- **Close** (Android only): closes the app without changing anything. On
  desktop, close the window. iOS has no Close choice: leave the app as usual.
  The message appears again at the next start.

On Android, the message appears only after the calculator PIN when the
calculator disguise is on. Speaking from the widget, the notification or a
headset button does nothing while data is damaged. Instead, a notification
says that the app's data needs attention, and the Speak widgets show the same
text; tap either one to open the app and see the message.

When AndBible cannot tell which database is damaged, the message names every
database holding your own data, and **Reset damaged data** moves all of them
aside in the same way.

When sync downloads data from the cloud, the downloaded database is checked
before it replaces yours. A damaged download is refused and your data on the
device is kept.

Temporary databases that AndBible can rebuild by itself (for example download
and search caches) are still replaced automatically, keeping the damaged file
in the same way. Files selected for import or restore are never moved aside.

## Recovery after repeated crashes on iOS

If AndBible detects repeated crashes within an hour, it offers a recovery screen
before opening its databases. If calculator protection is enabled, unlock it first.
Choose **Backup & Restore** to access recovery tools without starting the reading
workspace, or **Continue** to try normal startup again. The back button in recovery
Backup & Restore returns to the recovery screen.

Backgrounding the app does not count as a crash. The recovery screen itself is not
counted as another failed startup if the system closes the app while it is shown.

## How to backup your data

Opening and sharing files differs between platforms; see [Files and sharing](platform_differences.md#files-and-sharing).

1. From the main menu tap *Backup & Restore*.
2. Under *Backup* switch on the kinds of data you would like to back up. The
    switches are independent: you can switch on several at once, and
    *Backup to…* then backs each one up in turn.

    > - *Database* backs up your Application Settings, Bookmarks, Labels,
    >     Notes, Study Pads, Reading Plans, Workspaces, etc.
    > - *Documents* backs up your Bibles, Dictionaries,
    >     Commentaries, Maps, etc. (You will be prompted which modules you
    >     want to backup)
    > - *Application* backs up the .apk file (Android only; the switch is not shown on iOS and desktop)
3. Tap *Backup to…*.
4. Choose where you would like to send the backup:

    - *Phone Storage* (Android; you will be prompted to choose a folder on your device)
    - *Save to Files* (iPhone, iPad and Mac; you will be prompted to choose a place in the Files app)
    - *Share* (you will be able to choose from a list of installed applications)

    On Windows and Linux there is no such question: a save dialog opens straight away,
    and you choose the folder and file name there.

Document backups store each file path only once, even when selected modules share
files. If two installed versions provide the same path, the first selected version's
file is kept in the backup.

## How to restore your data

NOTE: If your backups were saved to cloud storage, download the backups to your
device before proceeding.

On the welcome screen (the *Advanced* tab) you can also choose *Restore Database File*. If the selected
file cannot be read or the backup is damaged, an error dialog appears. Dismiss
it to stay on the welcome screen and try again with a readable backup file.

You can cancel before database replacement begins. Once replacement starts,
AndBible finishes the selected restores and imports and clears the restored
sync configuration, even if the screen is closed. If the restore fails, for example
because the storage is full, or the app is stopped in the middle of it, AndBible puts
back the data that was on the device before the restore. The old data is deleted only
after the restored databases have been opened successfully. Data that you chose to
*Import* and that was already merged stays. When the storage is full, a backup or restore tells you to free up
space and try again, and does not offer an error report. If you restored several parts of the
backup and the problem was in one of them, the error message names it: restore again
and leave that part out.

While data is being restored, its device synchronization is turned off. This happens
only after you have answered all the questions, and only for the data that you
confirmed to restore. It stays off after a successful restore, also after one made from
the recovery screen. When you turn it on again, AndBible asks how to combine the restored
data with the data in the cloud. When a restore fails and
the earlier data is back, AndBible turns it on again. It may stay off if the app was
stopped in the middle of the restore, or if the earlier data could not be put back; you
can turn it on in its settings. The same is true for *Reset Databases*: synchronization
stays off after a reset, and is turned on again if the reset is cancelled or fails before
the data is deleted.

If the earlier data cannot be put back, AndBible keeps the files. Closing and opening the
app tries again. If that fails too, the reopened app shows the message
**AndBible can’t open some of your data** (see above), where you can also restore a
backup, or choose *Reset damaged data* to go on without that data. On Android the message
can also appear right after the failed restore. As long as the earlier data is not back,
AndBible does not make a database backup, as it would not hold all of your data.

To restore your *AndBible* data:

1. From the main menu, tap *Backup & Restore*.
2. Under *Restore or Import* switch on the kind of data you would like to
    restore (the switches are independent, so you can switch on both):

    - *Database* restores your Application Settings, Bookmarks, Labels,
        Notes, Study Pads, Reading Plans, Workspaces, etc.
    - *Documents* restores your Bibles, Dictionaries, Commentaries,
        Maps, etc.
3. Tap *Restore or Import from…*.
4. For *Documents*, if prompted, tap *Choose file* on the next dialog which indicates
    supported filetypes.
5. Select the zipped backup file on your device to restore your *AndBible* data.
6. For *Database*, AndBible asks *Restore or import the …?* for each backup section. For
    each section you can choose *Restore* (the existing data is removed and the
    data from the backup is loaded) or *Import* (the data from the backup is
    merged into your existing data).

!!! note

    Since version 5.0, you can choose exactly what to restore from a database
    backup — for example, only bookmarks or only workspaces — rather than
    restoring everything at once.

If the backup was made with a newer version of the app, AndBible may not be able to
restore all of it. It then names the sections that it has to leave out, and you can
restore the rest or cancel. To restore everything, update the app first.
A section that is damaged in the backup file is also named and left out.

When upgrading or restoring a database from before version 5.0, AndBible migrates
it to the current database format. If an old reading-plan table is missing or
lacks its required ID column, that table is skipped so the rest of your data can
still be migrated. Reading plans or reading progress from the skipped table
will not be available after migration.

For a legacy version-10 database with missing workspace tables, AndBible recreates
those tables empty before continuing the upgrade. Existing tables and their data
are preserved, but data from a missing table cannot be recovered this way.

You can also open a database backup (`AndBibleDatabaseBackup.abdb.zip`) from a file manager
or share it to AndBible (on Linux desktop, use **Open with**, see
[Opening files on Linux](desktop.md)). AndBible recognises it as a database backup and starts the
same restore as *Restore or Import*, asking which backup sections to restore, instead of
offering to install it as a module.

Document backups can also be selected using *Load Documents From Files*. AndBible
recognises them by their contents, even if the filename has changed, and asks *Restore the documents in this backup?*. If files already exist, a separate overwrite confirmation
appears. Cancel either confirmation to leave the existing files unchanged.

## Auto-Backups, Reset Databases and Last crash info

Below the restore buttons the *Backup & Restore* screen may show more sections:

- **Auto-Backups** lists the database backups AndBible has written automatically
    (for example when it opens a database saved in an older format). Each entry
    shows its date and the app version, with two buttons: *Export*, which saves
    the file elsewhere, and *Restore*, which restores from that file.
    A backup made when the app was updated shows *Before the update to v…* with
    the number of the new version: its data is from the version you had before.
    An entry named *mergeBackup-…* holds data that was set aside after an
    interrupted cloud sync **Merge**. The five newest of each kind of data are
    kept. Choose *Restore* and then import to add its
    data to what you have now.
- **Reset Databases** has a button for each database that can be reset to its
    initial empty state. This cannot be undone, so make a backup first.
- **Last crash info** shows the details of the app's last crash, which is useful
    when reporting a bug.

To restore you *AndBible* apk file:

1. Locate the .apk file you previously backed up.
2. Tap on the .apk file to install the *AndBible* application.

    - Note: You may need to give permission to allow your file manager
        application to install .apk files.
