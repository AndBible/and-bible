# AndBible snap

A strictly confined snap (`andbible`, core24, amd64) of the Linux desktop app. It repackages the jpackage app image
built by `:desktopApp:desktopTarball` (the same image the .deb and AppImage use); snapcraft compiles nothing.
CI builds and publishes it (`snap` job in `.github/workflows/desktop.yml`; channels and store setup in
`docs/desktop-release.md`, "Snap Store").

## Files

| File | Purpose |
|---|---|
| `snapcraft.yaml` | Snap definition: gnome extension, plugs, one dump part for the app image, one for the metadata |
| `prepare-snap.sh` | Stages a build directory in the final layout (`app/opt/andbible`, `metadata/usr/share/...`) from a tarball; checks its version against the metainfo; rewrites the `.desktop` Exec/Icon for the snap |

Shared with the other Linux packages, in `desktopApp/packaging/linux/`: the metainfo (version, summary, description;
`adopt-info`), the `.desktop` file and the icon.

## Behaviour inside the snap

- **Distribution:** `SNAP_NAME=andbible` (set by snapd) makes the app `DesktopDistribution.SNAP`: no GitHub update
  check and no "offer beta updates" setting; the Snap Store refreshes the snap. Another snap's name (a classic IDE
  snap leaks its `SNAP_*` variables to programs started from its terminal) changes nothing.
- **Data:** everything (Sword modules, databases, settings, logs, CEF cache) lives under `~/snap/andbible/common/`
  (`data/andbible`, `config/andbible`, `cache/andbible`), shared by all revisions, so a refresh copies nothing.
  `DesktopPaths` chooses this itself from `SNAP_USER_COMMON`; the gnome extension's `XDG_*` setup (GTK, fontconfig)
  is left untouched.
  The JVM's `user.home` is still the real home, so file dialogs open there (`home` plug). There is no migration from
  a .deb or AppImage install; restore an AndBible backup instead.
- **Sync credentials:** kept in `~/snap/andbible/common/config/andbible/secrets.properties` (0600, folder 0700) by
  `FileSecretBackend`, like Android's device-local preferences, instead of the OS keyring (the
  `password-manager-service` plug is not auto-connected in the store). The file is never part of an AndBible backup
  or of sync: backups zip only the named database files and Sword module folders. Snap confinement keeps it from
  other snaps. snapd's own snapshots (`snap save`, `snap remove` without `--purge`) and home-folder backup tools do
  copy `~/snap/andbible/common`, as with any plaintext config file. A failed write is reported to the sync screen
  instead of falling back to memory.
- **CEF:** `browser-support` without `allow-sandbox`; the Chromium sandbox is already off (`KcefWebEngine`).

## Local build

Needs Ubuntu 24.04 (or newer) with snapcraft (`sudo snap install snapcraft --classic`). `--destructive-mode` builds
on the host instead of in LXD; on a non-24.04 host use LXD (drop the flag).

```bash
./gradlew -PdesktopReleaseKind=beta :desktopApp:desktopTarball
packaging/snap/prepare-snap.sh desktopApp/build/compose/binaries/main/andbible-*-linux-x64.tar.gz /tmp/andbible-snap
cd /tmp/andbible-snap && snapcraft pack --destructive-mode
sudo snap install --dangerous ./andbible_*_amd64.snap
snap run andbible
```

Remove with `sudo snap remove --purge andbible` (`--purge` also drops `~/snap/andbible`).

## Smoke checklist (real Ubuntu, strict install)

1. `snap connections andbible`: `network`, `home`, `browser-support`, `opengl`, `audio-playback` and the gnome
   extension plugs connected; `removable-media` not.
2. The app starts; the Bible text renders (CEF); fonts look right (no tofu).
3. Download a module; it lands in `~/snap/andbible/common/data/andbible/sword`.
4. Search works.
5. Backup to a file: the save dialog opens in the real home; the file is written there.
6. Text-to-speech or other audio, if used.
7. Sign in to Nextcloud or WebDAV sync, quit, start again: still signed in, no password prompt.
   `stat -c %a ~/snap/andbible/common/config/andbible/secrets.properties` prints `600`.
8. No update prompt and no "offer beta updates" switch in the settings.
9. Install a second local build over it (a new revision): modules, settings and the sign-in are kept.
