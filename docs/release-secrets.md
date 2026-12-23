# Release secrets

How the internal release (`make release-internal`, skill `.claude/skills/release/`) handles the signing and store keys.
Design: `docs/superpowers/specs/2026-11-10-release-internal-one-touch-design.md` (private submodule).

## The bundle

The internal-release secrets live in one GPG file, `andbible-release-secrets.tar.gpg`, encrypted to the maintainer's card key
(the same key `keystore.properties.gpg` is encrypted to). The host keeps it in `~/.config/andbible-release/`; JailBee
mounts that directory read-only as `~/.release-secrets/` only when asked (`jailbee mount release-secrets <container>
--for 2h`).

Format 1 is a tar archive of regular files:

| Member | Content |
|---|---|
| `MANIFEST` | `format=1`, then one `member=<name>` line per member |
| `andbible.p12` | PKCS12 with only the `andbible` alias (the Play app signing key); key password = store password |
| `keystore.properties` | `storeFile=andbible.p12`, `storePassword`, `keyAlias=andbible`, `keyPassword` |
| `play-service-account.json` | Google Play service account key (fastlane `supply`) |
| `AuthKey.p8` | App Store Connect API key |
| `asc-api.env` | `ASC_KEY_ID`, `ASC_ISSUER_ID`, `ASC_TEAM_ID` (identifiers, not secrets; values only in that file) |

The release keystore on the host also holds other apps' keys; the bundle carries only `andbible`, so a release run never
has them in memory.

## Packing (once, and after a key changes)

The maintainer runs `scripts/release/secrets-pack.sh` in a container with the `release-secrets` mount and the GPG agent.
It decrypts `keystore.properties.gpg` (repo root), `release_keys.p12.gpg`, the one `*.json.gpg` and
`AuthKey_<ASC_KEY_ID>.p8.gpg` from the mount: **four touches**, each announced on its own line ("touch the YubiKey now
for ... (n/4)") with a pause between them and one retry after a missed touch. It exports only the `andbible` alias,
checks that its certificate is the Play app signing certificate, test-signs a throwaway jar, writes the bundle to
`.local/release/andbible-release-secrets.tar.gpg` (refusing to overwrite) and prints the host commands: install the
bundle into `~/.config/andbible-release/` (mode 0600) and delete the `.local/` copy. The old separate `.gpg` files are
then no longer read by the pipeline (`release_keys.p12.gpg` may stay for the other apps). Recipient: the key of
`keystore.properties.gpg`, read without decrypting; `--recipient <keyid>` overrides.

## One run

- **One touch.** After the preflight, `secrets_open_bundle` (`scripts/release/lib-secrets.sh`) runs exactly one
  `gpg --decrypt` of the bundle, piped straight into `tar -x` inside a private RAM filesystem (ramfs via `sudo -n mount`,
  tmpfs fallback; neither: the run stops before the decrypt). No intermediate file. The dir is 0700, members 0600, and the
  manifest and every member are checked.
- **Who reads what.** Gradle gets `ANDBIBLE_SIGNING_PROPERTIES=<RAM dir>/keystore.properties` (a path, not a secret) and
  runs with `--no-daemon`, so no daemon keeps the passwords; with the variable set it never runs `gpg`. `keytool` and
  `jarsigner` get passwords only through `:file` options. `fastlane supply` reads the JSON by path (`--json_key`). The Mac
  receives only `AuthKey.p8`, streamed over ssh stdin onto a per-run RAM disk that is detached right after the archive
  run (and again by the exit trap). The keystore and the Play JSON never leave the container's RAM.
- **Never** on argv, in an environment variable's value, in a log, in `/tmp` outside the RAM dir, or on disk.
- **How long.** The RAM dir lives for the run (about 20 minutes): it is shredded and unmounted when both branches have
  ended, after success, a failure, `Ctrl-C` or `kill`. `kill -9` of the top process is the one case no trap covers: the
  next `release-internal` run (which holds the release lock) wipes any stale `release-secrets.*` dir before it decrypts,
  and `scripts/mac-remote.sh cleanup` detaches stale `asckey-*` volumes on the Mac.
- **No session.** A retry is a new run with a new touch; it reuses built artifacts, not decrypted secrets.

## Explicit Gradle signing

Gradle reads signing credentials only when explicitly requested:

- `ANDBIBLE_SIGNING_PROPERTIES=<path>` loads that properties file and never runs GPG, even if
  `-Pandbible.sign=true` is also passed. The internal release pipeline already uses this route.
- Otherwise, `-Pandbible.sign=true` decrypts the repo-root `keystore.properties.gpg` in memory.
  A missing encrypted file is a build error. The manual `make install-prod`, `make bundle`,
  `make accrescent` and `make accrescent-debug` targets pass the flag for you.

Without either opt-in, Gradle never decrypts Android signing credentials and Android release
artifacts are unsigned. Task names containing `Release` (Android, desktop or iOS) do not enable
Android signing; desktop and iOS signing are configured separately.
`ANDBIBLE_RELEASE_KEYSTORE` only overrides the keystore path after credentials are loaded;
it does not enable signing on its own.

## Flatpak repository signing key

The official Flatpak repository has a dedicated OpenPGP key, created on 2026-12-23 in the orchestrator container at the
maintainer's request. It does not expire; its fingerprint is `BEB7 E4E9 CA49 66F0 A374 900A A468 93EF 80D4 8B45`.
The unencrypted private key existed only in a RAM directory and is not in the internal-release bundle. The public half
is `keys/andbible-flatpak.asc` in `AndBible/flatpak`.

The maintainer keeps the encrypted private key, `andbible-flatpak-signing-key.asc.gpg`, in their own backup, outside this
checkout. It is encrypted to the maintainer's OpenPGP key: decryption requires the YubiKey, and there is no backup
passphrase. **It is the only readable copy**, because GitHub never shows a stored secret. The GitHub Actions environment
secret is `FLATPAK_GPG_PRIVATE_KEY` in the `signing` environment of `AndBible/flatpak`, restricted to `main`; only the
signing step receives it. Restore the same key from the offline backup if the secret is lost. Replacing the key forces
every user to add the Flatpak repository again. See the
[one-time host setup](desktop-release.md#flatpak-repository-flatpakandbibleorg).

## Apt repository signing key

The official apt repository (`deb.andbible.org`) has its own dedicated OpenPGP key, so that one leak does not affect the
Flatpak too. It was created on 2026-12-23 in a JailBee container at the maintainer's request. It does not expire; its
fingerprint is `3208 A9A5 2979 FDDE B32B 4E8D B02F 4458 2311 D0B3`. The unencrypted private key existed only in a RAM
directory and is not in the internal-release bundle. The public half is `keys/andbible-apt.asc` in `AndBible/deb`.

The encrypted private key was written to `.local/release/andbible-apt-signing-key.asc.gpg`; the maintainer moves it to
their own backup, outside this checkout. It is encrypted to the maintainer's OpenPGP key: decryption requires the YubiKey,
and there is no backup passphrase. **It is the only readable copy**, because GitHub never shows a stored secret. The GitHub
Actions environment secret is `APT_GPG_PRIVATE_KEY` in the `signing` environment of `AndBible/deb`, restricted to `main`;
only the signing step receives it. Restore the same key from the backup if the secret is lost. Replacing the key forces
every user to download the new `andbible.asc`; until then their `apt update` rejects the repository. See the
[one-time host setup](desktop-release.md#apt-repository-debandbibleorg).

Before signing, the publisher requires GitHub's attestation that `desktop.yml` built the package at the release tag. That
stops a package uploaded by hand, but not someone who can push a `production-*` tag to `and-bible` with an edited workflow.
Limit who can create those tags with a repository ruleset.

## Host commands

| When | Command |
|---|---|
| Before a run | `jailbee mount release-secrets <container> --for 2h` |
| Android branch | `jailbee net egress add <host> <container>` for `androidpublisher.googleapis.com`, `oauth2.googleapis.com`, `www.googleapis.com` (never in the shared `.jailbee/config.yaml`) |
| iOS branch | `jailbee mount mac-ssh <container>` |
| Store promotion, publish, status (Android) | the same three Play hosts as the Android branch (`make release-promote`, `release-publish`, `release-status`) |
| Store promotion, publish, status (iOS) | `jailbee net egress add api.appstoreconnect.apple.com <container>` (App Store Connect API, run from the container; S1: only this host was needed for read calls; screenshot upload hosts unknown until the first production run) |
| After the run | `jailbee unmount release-secrets <container>`; `jailbee net egress rm <host> <container>` for the three Play hosts and `api.appstoreconnect.apple.com` |

Store promotion and publish use the same bundle and the same one-touch run as `release-internal`; the release skill
(`.claude/skills/release/SKILL.md`) gives the order and the host lines to print after each step.
