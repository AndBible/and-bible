# Flatpak packaging for Flathub

This directory builds AndBible from source for the parked Flathub submission. The
[official Flatpak repository](../../docs/desktop-release.md#flatpak-repository-flatpakandbibleorg) is maintained
separately in [AndBible/flatpak](https://github.com/AndBible/flatpak) and repackages the production release tarball.

**Status: parked (decided 2026-12-19).** The maintainer does not submit to Flathub for now. Flathub's [Generative AI policy](https://docs.flathub.org/docs/for-app-authors/requirements#generative-ai-policy) forbids AI-generated or AI-assisted content in manifests, and the first submission, [flathub/flathub#11691](https://github.com/flathub/flathub/pull/11691), was closed. The manifest in this directory is AI-assisted and cannot be submitted as is: Flathub needs a human-written manifest. It waits for a policy change or a volunteer. The `flatpak` build job and its CI artifact stay; the `flathub-update` job, `scripts/github-release.sh` approval waiter and result line are skipped while the repository variable `FLATHUB_ENABLED` is not `true` (the release script then prints "Flathub: disabled (FLATHUB_ENABLED not true)").

**To re-enable:** set the repository variable `FLATHUB_ENABLED` to `true` (Settings > Variables) and the environment secret `FLATHUB_REPO_TOKEN` of "And Bible Builds", after a human-written manifest has been accepted by Flathub.

The manifest targets x86-64 and uses the freedesktop 25.08 SDK, OpenJDK 17 and Node 24. The JCEF archive and Android SDK components are pinned build inputs; the application runs with its bundled Java runtime. Network and Secret Service are available at runtime, but host files are accessed through portals rather than a home-directory grant.

## Regenerating sources

Install `flatpak-node-generator` from flatpak-builder-tools commit `9d86d336a39b9af38b86f114b6ce5820fe260f91`, and provide JDK 17, the Android SDK, Node 24 and network access. Run `bash packaging/flatpak/update-sources.sh` from the repository root. The script generates npm cache sources without Playwright browsers, generates Gradle sources per project with flatpak-gradle-generator 1.8.0, merges them, downloads each remote input to verify the existing digest and add SHA-256, and replaces the source lists only on success. Review the diff and validate a clean offline build after changes to dependencies. Identical Maven mirror content is coalesced by digest; differing bytes at the same Maven path are retained in alternate repository roots, which the offline init script also registers. Only the reviewed, dependency-equivalent Kotlin marker POM digest pair may differ; any other conflicting Maven content fails generation and requires inspection. `python3 -I packaging/flatpak/test-source-merge.py` exercises this behavior. The classpath selection intentionally includes JVM development/compiler tooling and plugin buildscript dependencies as well as release runtime dependencies; a slightly larger pinned closure is preferable to missing lazily created packaging inputs.

### Staleness guard

The `flatpak-sources` job in `.github/workflows/desktop.yml` (the `flatpak` job needs it) runs `bash packaging/flatpak/check-sources.sh`. It reruns the Gradle source generator for all projects, merges the result and fails with the list of missing files when `gradle-sources.json` lacks any of them, so a new or bumped dependency fails in a normal job instead of deep inside flatpak-builder. It skips the SHA-256 downloads and the node sources, so it takes a few minutes. Extra stale entries do not fail it. The fix is `bash packaging/flatpak/update-sources.sh` and committing the result.

Install the pinned node generator in an isolated tool environment:

```bash
pipx install 'git+https://github.com/flatpak/flatpak-builder-tools.git@9d86d336a39b9af38b86f114b6ce5820fe260f91#subdirectory=node'
```

Gradle downloads the pinned generator through the generation-only init script. The regeneration script discards only its enumerated generator outputs before running, then requires every output, so unrelated stale project files cannot enter the merged list.

## Local build

Install flatpak-builder and the 25.08 freedesktop runtime, SDK and OpenJDK 17 and Node 24 SDK extensions. Populate flatpak-builder's source cache first with `flatpak-builder --download-only build-dir packaging/flatpak/org.andbible.AndBible.yml`; then use `flatpak-builder --force-clean --disable-download --repo=repo build-dir packaging/flatpak/org.andbible.AndBible.yml`. The second command must succeed without downloads; an existing Gradle cache is not a substitute for a complete source list. Install the resulting repository with `flatpak build-update-repo repo` and `flatpak install --user repo org.andbible.AndBible`, then run `flatpak run org.andbible.AndBible`.

## Flathub submission

Fork `flathub/flathub`, create its `new-pr` branch and add the manifest, source lists and packaging files, including `flathub.json` at the submission repository root. It limits Flathub to `x86_64`, the only supported Linux distribution architecture; the pinned JCEF payload is not usable on aarch64. The local KCEF archive override also requires a trusted platform digest, so it is supported only for pinned Linux x64 and Windows x64 inputs; other development hosts retain the original downloaded-checksum path, not an unverified offline bypass. Submit the branch as a pull request and follow Flathub review. Domain verification is a separate maintainer action: publish the Flathub verification token at `https://andbible.org/.well-known/org.flathub.VerifiedApps.txt` as directed by Flathub. Neither submission nor domain verification is performed by the build.

`packaging/flatpak/prepare-flathub-submission.sh <tag> <commit>` writes the exact `new-pr` branch files and host steps to `.local/flathub-submission/<tag>/` (no network).
