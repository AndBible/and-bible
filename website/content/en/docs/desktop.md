# AndBible on Windows and Linux

<!-- if beta -->
!!! note "Public beta"
    AndBible for Windows and Linux is new in AndBible 6.0, which is in public beta. Please
    [report the problems you find](#reporting-a-bug).

AndBible runs on Windows and Linux as well as on Android, iPhone, iPad and Mac. It is the same app; see [Platform differences](platform_differences.md) for what differs. The recommended way to get AndBible for Windows is the [Microsoft Store](https://apps.microsoft.com/detail/9MZ52K1LQRBZ), which keeps it up to date. The easiest way to get AndBible for Linux is the [Snap Store](https://snapcraft.io/andbible) (`sudo snap install andbible --beta` for the beta), which keeps it up to date. The [Flatpak](#flatpak) and the [apt repository](#apt-repository) offer stable releases only. The Linux `.deb` and AppImage of the beta are on the newest *Beta release* on the [GitHub releases page]({{ beta_release }}). For step-by-step installation see [Getting started](getting_started.md).
<!-- else -->
AndBible runs on Windows and Linux as well as on Android, iPhone, iPad and Mac. It is the same app; see [Platform differences](platform_differences.md) for what differs. The recommended way to get AndBible for Windows is the [Microsoft Store](https://apps.microsoft.com/detail/9MZ52K1LQRBZ), which keeps it up to date. The easiest way to get AndBible for Linux is the [Snap Store](https://snapcraft.io/andbible) (`sudo snap install andbible`), which keeps it up to date. You can also install the [Flatpak](#flatpak), or use the [apt repository](#apt-repository) on Ubuntu and Debian. The Linux AppImage, and the `.deb` for computers without an internet connection, are on [GitHub Releases](https://github.com/AndBible/and-bible/releases/latest). For step-by-step installation see [Getting started](getting_started.md).
<!-- end -->

![AndBible on Linux: the King James Version with Strong's numbers beside a Greek dictionary entry](images/desktop-linux.webp)

On a Mac there is no separate desktop build. Install the iPad app from the [App Store](https://apps.apple.com/us/app/andbible-bible-study/id6774904527) on an Apple Silicon Mac; Intel Macs are not supported.
<!-- if testflight -->
The 6.0 beta for Mac is the iPad app's [TestFlight beta]({{ testflight }}).
<!-- end -->
<!-- if beta -->
<!-- if not testflight -->
The 6.0 beta for iPhone, iPad and Mac is coming soon through TestFlight; until then the App Store has the current version.
<!-- end -->
<!-- end -->

## Opening AndBible again

Launching AndBible while it is already running asks the existing window to come to the front,
restoring it if it is minimized. Files passed to the second launch are sent to the running app too.
This also works while the startup recovery screen is open. If the main window is still being created,
activation and incoming files wait for startup to finish.

If the running instance does not respond within a few seconds, the second launch shows an error dialog
and writes a message to standard error instead of silently reporting success. After you dismiss the
dialog, the second launch exits with an error. In headless mode, it only writes to standard error.
Switch to the running instance and try again; any incoming files have not been confirmed as delivered.
Your window manager may restrict whether an application can take focus or switch workspaces automatically.

## Windows reading engine

On Windows x64, AndBible uses the system **Microsoft Edge WebView2 Evergreen Runtime** for document text. Windows normally keeps this runtime up to date independently of AndBible. The MSI includes the small WebView2 loader, not a bundled Chromium browser.

If WebView2 is missing or cannot start, AndBible shows an error with the [WebView2 Runtime download link](https://developer.microsoft.com/microsoft-edge/webview2/) and the log file location, then closes. Install or repair the Evergreen Runtime and try again. The app does not download a browser at startup.

The reading view requires the Direct3D graphics renderer. If the window uses a different renderer, AndBible shows a graphics-specific error instead of an empty reading window. Remove any forced software/OpenGL renderer override and check your graphics driver; installing WebView2 alone does not solve a graphics-renderer error. Diagnostic details are logged in `%APPDATA%\AndBible\logs\andbible.log` and included in bug reports.

The Direct3D renderer needs a graphics adapter with Direct3D 12 feature level 12_0 or newer. A few older adapters are excluded by AndBible's graphics library even when they report Direct3D 12 support (for example Intel HD Graphics 520). On a laptop with two graphics adapters, AndBible checks at startup whether the adapter Windows offers first can run Direct3D; if it cannot, AndBible switches to the other adapter when that one can. The log lists each adapter and why it can or cannot be used. If no adapter is suitable, the error names them; a newer graphics driver may help, but some older adapters cannot run the reading view. If the error does not list any graphics adapters, you can also try choosing AndBible's graphics processor in Windows **Settings > System > Display > Graphics** (add `AndBible.exe`, then **Options**, **Power saving** or **High performance**) and start AndBible again.

Switching workspaces reuses the reading pages. Returning to a workspace restores its StudyPad, Bible and commentary panes without restarting the browser page.

### Opening backups and document files with the Windows MSI

The MSI lists AndBible as an **Open with** candidate for ZIP, EPUB, SQLite (`.sqlite3`), CSV,
JPEG/PNG/WebP image files and TrueType (`.ttf`) fonts, without making it the default. Existing ZIP, CSV, font and image defaults are left unchanged.
If you have not explicitly chosen a ZIP default, Windows may show its own new-app chooser after installation;
keep **File Explorer** there to continue browsing archives rather than opening them in AndBible. Backups and module ZIPs remain openable from
**Backup & Restore** or **Load Documents From Files** inside AndBible. To open one from Explorer,
choose **Open with > AndBible**; do not choose **Always** unless you want all files of that type to
use AndBible. The MSIX package also supports **Open with** without replacing an existing default.

If an older MSI changed a default, choose your preferred application in **Settings > Apps > Default apps**.
An explicit choice saved in Windows is not reset by AndBible. Upgrading removes the old MSI's generic
registrations, but does not change choices you saved yourself.

## Linux packages

AndBible for Linux comes as a snap, a Flatpak, a `.deb` (also from an apt repository) and an AppImage, all for 64-bit Linux
(amd64 / x86_64). All four packages include Chromium (KCEF).

### Snap

The snap is published on the [Snap Store](https://snapcraft.io/andbible). Install it with
`sudo snap install andbible`.
<!-- if beta -->
The `--beta` option (`sudo snap install andbible --beta`) selects the public beta channel.
<!-- end -->
snapd updates it automatically in the background, so the app's own update check is off in the snap and
its update settings are not shown.

The snap runs confined. It can use the network and read and write your home folder, so the file
dialogs reach your documents and downloads. Hidden folders in your home folder are not reachable from
it, and neither are USB drives or other removable media until you allow it with
`sudo snap connect andbible:removable-media`. If you need a module or backup from such a place, copy it
into your home folder first.

Sync credentials are kept in a protected file (readable only by you) in the snap's data folder, not in
a system password manager. Data locations are listed under [Where your data lives](#where-your-data-lives).
To remove the snap together with its data, use `sudo snap remove --purge andbible`.

### Flatpak

Install AndBible from its [official Flatpak repository](https://flatpak.andbible.org):

```
flatpak install --user https://flatpak.andbible.org/andbible.flatpakref
```

The repository offers stable releases only. Flatpak may offer to add the source of the runtime it needs.
Update AndBible with `flatpak update` or through your software centre if it supports Flatpak.
AndBible's own update check is off in the Flatpak.

The Flatpak cannot access your home folder directly. To open a backup or other file, select it
through the system file dialog. AndBible stores sync credentials in your desktop keyring.

When switching from another package type, AndBible does not move your data automatically.
[Back up your data and restore it](backup_restore.md) in the Flatpak before removing the old installation.
To uninstall the Flatpak **and delete its local data**, run
`flatpak uninstall --delete-data org.andbible.AndBible`. Omit `--delete-data` to keep the data.

### Apt repository

On Ubuntu 24.04, Ubuntu 26.04 and Debian 13 you can install the `.deb` package from AndBible's
[official apt repository](https://deb.andbible.org). The first two commands add the repository and its signing
key, and are needed only once:

```
sudo curl -fsSL -o /etc/apt/keyrings/andbible.asc https://deb.andbible.org/andbible.asc
sudo curl -fsSL -o /etc/apt/sources.list.d/andbible.sources https://deb.andbible.org/andbible.sources
sudo apt update && sudo apt install andbible
```

If `curl` is missing, install it first with `sudo apt install curl`.

The repository offers stable releases only. AndBible is updated together with the rest of your system, for example
with `sudo apt update && sudo apt upgrade`, so the app's own update check is off in stable releases. The first
releases in the repository may still offer an update from GitHub; you can ignore that offer.

<!-- if beta -->

A beta `.deb` that you installed yourself keeps its own [update check](#update-checks), because the repository has no
betas.

<!-- end -->

If you already installed the `.deb` package yourself, run the same commands. They upgrade the app in place if the repository has a newer version, and your
data stays in your home folder.

The package does not install on older systems such as Ubuntu 22.04, Linux Mint 21 or Debian 12. Use the snap, the
Flatpak or the AppImage there.

To remove the app and the repository, use these commands. Your data stays in your home folder:

```
sudo apt remove andbible
sudo rm /etc/apt/sources.list.d/andbible.sources /etc/apt/keyrings/andbible.asc
```

### Opening backups and document files on Linux

AndBible does not register as a handler for generic file types such as ZIP, CSV, TTF, images,
EPUB or SQLite databases. This avoids making it the default app for files that belong in other
applications. Double-clicking an AndBible backup (`*.abdb.zip`) or a module ZIP therefore does
not automatically open AndBible either.

- For database backups, use **Backup & Restore** in AndBible's main menu, select **Database**,
  then **Restore or Import from…**. See [Backup and Restore](backup_restore.md#how-to-restore-your-data).
- For module ZIPs, document backups (`*.abmd.zip`), EPUBs and other supported document files,
  use **Load Documents From Files**. See [Load Documents](documents.md#load-documents).
- Alternatively, use your file manager's **Open with** action and select AndBible. You may need
  to show all applications or enter a custom command, such as `/opt/andbible/bin/andbible` for the
  `.deb` install (or the path to your AppImage; the snap is started with `snap run andbible`). Do not
  select **Always use** unless you want AndBible to handle all files of that type.
- To open a file from the command line, pass its path to the launcher, for example
  `/opt/andbible/bin/andbible /path/to/backup.abdb.zip` for the `.deb`. With Flatpak, forward the file
  into the sandbox: `flatpak run --file-forwarding org.andbible.AndBible @@ /path/to/file @@`.

If an older installation made AndBible the default for one of these types, choose your preferred
application in the file manager's **Open with** or your desktop's default-application settings.
Removing AndBible's advertised file types does not reset an explicit default you previously saved.
If you integrated an older AppImage with AppImageLauncher or appimaged, remove and redo that
integration (or delete the old `~/.local/share/applications/*andbible*.desktop` file), because the
integrated copy still lists the old file types.

## Desktop UI scale

On Windows, AndBible follows Windows' display scaling, including fractional scales such as 125% and 150%.
The interface and the WebView2 reading pane use the same density; moving the window to another monitor
lets Windows update its native DPI rather than applying that scale twice.

To make the whole interface smaller or larger, open **Application preferences** and choose **UI scale**
(50%, 60%, 67%, 75%, 80%, 90%, 100%, 110%, 125%, 150%, 175% or 200%), then close and restart AndBible.
The row explains what the setting changes and ends with **Current value: 100%** (or your chosen value).
This preference is available only in the Windows and Linux desktop builds, not on macOS.
It multiplies your display scale: 75% on a Windows display set to 150% gives an interface at 112.5%.
At a 100% display scale, the 50% preset gives a 50% interface on Windows and the normal Linux off-screen
engine. On Windows it scales Compose menus, toolbars, dialogs and controls, and the WebView2 reading
pane follows the same scale (including document text and inline controls). It does not change the document's font-size setting or the Windows desktop scale.
At startup, the detected scale multiplied by the preset is limited to 50%-400%; for example, a 300% display with the 200% preset uses 400%, not 600%.
The default is 100%, which follows the operating system's scale without adjustment; AndBible does not
shrink the interface automatically based on screen size. The preference is stored on this device, not
synchronized. The **font size multiplier** remains separate: it changes document text, not menus and toolbars.

For troubleshooting, `ANDBIBLE_UI_SCALE` or `-Dandbible.uiScale` sets an absolute app scale and takes
precedence over this preference on Windows and Linux. Explicit JDK scale settings (`-Dsun.java2d.uiScale`
or `J2D_UISCALE`) also take precedence over the preference. The **UI scale** row keeps showing your saved
preset and says **overridden this session** when a startup override takes precedence. Changing the preset
still saves it for a later launch without an override. For example, from PowerShell:

```powershell
$env:ANDBIBLE_UI_SCALE = "1.25"
& "$env:LOCALAPPDATA\AndBible\AndBible.exe"
```

Use your installation's actual executable path if different. Remove the environment override to use
automatic display detection and the UI scale preference again. The selected scale is recorded in the
startup log; on Windows this is `%APPDATA%\AndBible\logs\andbible.log`.

## Display scaling on Linux

AndBible follows your desktop's display scale: the menus, toolbars and the Bible text get the same size as in other apps. It reads the scale that GNOME, KDE Plasma and Xfce publish for X11 apps (the `Xft.dpi` setting, which also includes GNOME's "Large Text" setting), or `GDK_SCALE` when it is set. On Wayland the app runs through Xwayland, so the scale comes from what the desktop gives Xwayland apps.

If the size is still wrong, set it yourself with the `ANDBIBLE_UI_SCALE` environment variable, from `0.5` to `4` (fractions such as `1.25` work, as do `125%` and `120dpi`):

```bash
ANDBIBLE_UI_SCALE=1.5 andbible
```

For Flatpak, use:

```bash
flatpak run --env=ANDBIBLE_UI_SCALE=1.5 org.andbible.AndBible
```

Good to know:

- The scale is read when the app starts. After changing the desktop's scale or `ANDBIBLE_UI_SCALE`, restart AndBible.
- When started with `-Dandbible.kcef.rendering=windowed`, the app rounds the final scale (including the UI scale preference or environment override) to a whole number, including for Bible text. The result is at least 100%: at a 100% desktop scale, the 50% and 60% presets both stay at 100% in this fallback mode. For example, a final scale of 125% becomes 100% and 150% becomes 200%. The **UI scale** row includes its description and both your chosen preset and the effective scale for the current session, for example **Current value: 125% (this session: 200%)**. Changing a preset updates the chosen percentage immediately, but the effective session scale stays unchanged until restart. The normal off-screen engine supports fractional scales.
- `GDK_SCALE` is treated as a detected desktop scale, so the UI scale preference multiplies it. It does not mark the preference as overridden.
- Explicit `-Dsun.java2d.uiScale` and `J2D_UISCALE` values take precedence over the UI scale preference, as does disabling JDK scaling with `-Dsun.java2d.uiScale.enabled=false`.
- On GNOME with fractional scaling where X11 apps are not scaled natively (they look slightly blurry), GNOME enlarges the whole app window itself. There `ANDBIBLE_UI_SCALE` multiplies with GNOME's scale: `1.25` makes the app 25 % larger than other apps.

The startup log records the chosen scale and where it came from in a line starting with `display scale`.
If no scale was found, the line says why. Include that line when you [report a scaling problem](#reporting-a-bug).

## Keyboard and mouse {#keyboard-and-mouse}

The desktop app can be used with the keyboard and the mouse. Among others: **Ctrl+F** searches, **Ctrl+B**
or **Ctrl+L** opens the *Book Chooser*, **Ctrl+Tab** switches windows, **Ctrl+Plus**, **Ctrl+Minus**
and **Ctrl+0** (or **Ctrl** and the mouse wheel) change the text size, **Ctrl+,** opens
*Application preferences*, **F11** toggles fullscreen, **Alt+Left** or the mouse back button goes back, also to the
previous place in your reading history, and **Esc** closes what is open. **Ctrl+=** also enlarges the text. **Ctrl+H** or **Ctrl+Y** (**Cmd+Y** on macOS) opens the *History* list. In the search results, **Enter** opens the highlighted result (also from the search field while the results of the same query are shown) and the arrow keys move the selection. See the full list, with the Android and iOS keys, in
[Keyboard Shortcuts](navigation.md#keyboard-shortcuts).

In the reading view, **Ctrl+S** (**Cmd+S** on macOS) runs **Sync now**, using the same
synchronization and status feedback as the menu action. If synchronization is not set up, it opens
*Device synchronization* settings instead. This shortcut is not intercepted while a StudyPad or note editor
has focus, or on the AI prompt editor screen.

Some of those keys (**Ctrl+W**, **Alt+M**, **Alt+O** and **Alt+Up**/**Alt+Down**) are handled by the
reading page itself, so the keyboard focus must be in a reading window for them to work.

**F6** and **Shift+F6** move the keyboard focus between the toolbar, the text and the window buttons, and **Tab** moves from
button to button; see [Moving the keyboard focus](navigation.md#keyboard-focus). The buttons of the reading view have names,
roles and states for a screen reader. On Windows a screen reader reaches them through Java Access Bridge.

In the main menu, **Up**, **Down** and **Tab** move between the items and **Enter** opens the selected one.
**Page Up**, **Page Down**, **Home** and **End** scroll the open menu, list or settings page. While a text field or a
reading window has the keyboard focus, it uses these keys itself.

Menus, lists and settings pages that do not fit in the window have a scrollbar at the edge. Drag it, or click above or
below it to move one page. The mouse wheel works too.

The mouse has no press and hold: the right button replaces it. Right-click a window button to open its
menu, right-click the check mark that marks a chapter as read to open the read history, and right-click
selected text in the Bible to open the selection menu. A left click on a verse opens the verse menu. A
horizontal mouse wheel or a sideways touchpad gesture acts as a swipe gesture.

On a Windows computer with a touch screen, a finger works in the Bible text much as on a phone: drag up or
down to scroll, swipe sideways to change the chapter (or the page), tap a verse to open the verse menu, and
press and hold a word to select that word and open the selection menu. A finger selects one word only; to select
more text, use the mouse. The main menu, other menus, lists and settings pages also scroll with a finger.
On Linux a finger still works as a mouse.

## Update checks

The Microsoft Store version, the Linux snap, the Flatpak and stable releases from the
[apt repository](#apt-repository) do not use the app's update check. Use the Microsoft Store, snapd, Flatpak or
apt, respectively, to keep those installations up to date. If you remove or disable the apt repository but keep the
app, its own update check comes back. An Ubuntu release upgrade can disable the repository: run the first two
commands of the [setup](#apt-repository) again.

Eligible GitHub builds ask whether to check for updates. If you agree, AndBible contacts GitHub once a week by default. GitHub sees your IP address and the app version in the user agent. No cookies or device identifier are sent. Use **Check for updates** in *Application preferences* (in the main menu; the row is at the end of the list) to choose how often: daily, weekly, monthly or never. An earlier "yes" becomes weekly and an earlier "no" becomes never. When a newer version is found, choose **Download** to open its GitHub release page; you install it yourself. **What's new** opens the release notes on andbible.org for the offered version, or this update-checks guide if that version has no release-notes page yet. The update offer stays available after you open the notes, so you can still download, postpone or skip that version. Reading the notes does not skip the version or postpone the next reminder. Instead of installing, you can choose **Remind me tomorrow**, **Remind me in a week** or **Remind me in a month**; AndBible then stays quiet until that time, even across restarts. **Skip this version** hides that release and offers only a newer one. To stop checking, select **Don't notify me about updates** before closing the offer, which sets **Check for updates** to never. You can turn checks back on using **Check for updates** in *Application preferences*. The update check never offers a release that is less stable than the one you have installed.
<!-- if beta -->

**Offer public beta updates** (also in *Application preferences*) decides whether public beta versions are offered. It is on by default when you have a public beta installed and off by default when you have a production release installed. Turn it on in a production install to be offered newer public betas. Turn it off in a beta install to be offered production releases only: you then wait until a production release is newer than your beta, and are never moved to an older version. The setting is not shown for MSIX package installs (such as the Microsoft Store version), production installs updated by the apt repository and development installs, which do not use this update check, nor for developer test builds, which always see every channel.

A beta `.deb` uses this update check even if you have added the [apt repository](#apt-repository), which has no betas.

<!-- end -->

## If AndBible cannot start

The startup error screen shows the error details and the log folder under your data directory. Choose **Open log folder** to inspect `andbible.log`, or **Report a bug** to prepare a diagnostic report and open your mail application. These actions work even when the app cannot finish starting. If your data directory is not writable, fix its permissions first so a report can be saved.

A module that fails during discovery is logged and skipped so the remaining documents can load. Include `andbible.log` when reporting a document that disappeared after restarting. EPUB documents installed through document sync can be opened after a cold start, just like other installed documents.

## Where your data lives

On Linux, AndBible stores data in `$XDG_DATA_HOME/andbible` (normally `~/.local/share/andbible`), configuration in `$XDG_CONFIG_HOME/andbible` (normally `~/.config/andbible`), and cache in `$XDG_CACHE_HOME/andbible` (normally `~/.cache/andbible`).

In the snap, everything is kept under `~/snap/andbible/common/`: data in `~/snap/andbible/common/data/andbible` (Bible documents in its `sword` folder), configuration in `~/snap/andbible/common/config/andbible` and cache below the same folder.

In the Flatpak, everything is kept under `~/.var/app/org.andbible.AndBible/`: data in `data/andbible`
(Bible documents in its `sword` folder), configuration in `config/andbible` and cache in `cache/andbible`.

On Windows, data is in `%APPDATA%\AndBible`, configuration in its `config` subdirectory, and cache in `%LOCALAPPDATA%\AndBible\cache`. Bible documents are stored in the `sword` directory under the data directory.

## Known limitations {#known-limitations}

- Printing is not available.
- There is no Speak (text to speech), no *Keep screen on* and no tilt to scroll; see
    [Platform differences](platform_differences.md). The Memorize view therefore has no *Listen in Loop* here.
- There is no find in the current page. Use the search in the app to search in a Bible instead.
- Your reading position is saved when you close the window. A forced kill (SIGKILL or *End process*) or a power cut can lose changes since the previous save.

See also [Platform differences](platform_differences.md).

## Reporting a bug {#reporting-a-bug}

In the app open the main menu (☰), then *Feedback / bug report* (in its *Contact* group). Please tell us your operating system and version, whether you use Wayland or X11 on Linux, and what you were doing when the problem happened.

The app first asks you where to save the report file. A short dialog then always shows what to do next, whether or not an email program can be opened:

- send an email to `errors.andbible@gmail.com` (*Copy address*);
- attach the saved report file, whose full path is shown (*Copy file path*, *Open folder*), because an email link cannot attach files itself;
- use the suggested subject, for example `AndBible 6.0.1255 bug: <short description>` (*Copy subject*), replacing the placeholder with a few words;
- in the message, tell us what you did and what happened.

When you close the dialog, AndBible tries to open your email program with a prepared message that already holds the device and version details. If none opens (common on Linux), use the copied address and subject in any email program. The report file contains only device and version details and the log; what you did and what happened go in your email.

On Linux, if you need to find `andbible.log` yourself, look in the folder for your package:

- Snap: `~/snap/andbible/common/data/andbible/logs`
- Flatpak: `~/.var/app/org.andbible.AndBible/data/andbible/logs`
- `.deb` and AppImage: `~/.local/share/andbible/logs` by default
