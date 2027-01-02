TMP:=$(shell mktemp -d)

# Release order: 1. make bump-version (container: version + changelog commit, no tag, no push);
# 2. make release-internal (Play internal + TestFlight; the maintainer tests that build);
# 3. on the host, after testing: make github-release-beta | github-release | github-release-test COMMIT=<sha>
#    (tags the tested commit, pushes, approves CI; release-internal's summary prints the exact line).
# Version code step; e.g. `make bump-version STEP=100` leaves a gap
# of version codes free for current-stable bug-fix releases. SUFFIX=<value> sets versionNameSuffix (SUFFIX= empties it).
STEP ?= 1
bump-version:
	./scripts/bump-version.sh --step $(STEP) $(if $(filter command line,$(origin SUFFIX)),--suffix "$(SUFFIX)",) $(if $(YES),--yes,)
GITHUB_RELEASE_ARGS = $(if $(COMMIT),--commit $(COMMIT),) $(if $(DRY_RUN),--dry-run,)
github-release:
	./scripts/github-release.sh $(GITHUB_RELEASE_ARGS)
github-release-beta:
	./scripts/github-release.sh --beta $(GITHUB_RELEASE_ARGS)
github-release-test:
	./scripts/github-release.sh --test $(GITHUB_RELEASE_ARGS)

tx-push-sources:
	tx push -s -r andbible.play-store-main-description
	tx push -s -r andbible.and-bible-stringsxml
	tx push -s -r andbible.bibleview-js


tx-push-all:
	tx push -s -t -r andbible.play-store-main-description
	tx push -s -t -r andbible.and-bible-stringsxml
	tx push -s -t -r andbible.bibleview-js

tx-pull:
	tx pull --force --all
	cp app/src/main/res/values-zh/strings.xml app/src/main/res/values-zh-rTW/strings.xml
	# Download language corrections to english (en_GB in transifex, mapped to en via transifex config)
	tx pull -l en_GB --force --minimum-perc 1 -r andbible.and-bible-stringsxml
	tx pull -l en_GB --force --minimum-perc 1 -r andbible.bibleview-js
	tx pull -l en_GB --force --minimum-perc 1 -r andbible.play-store-main-description
	rm play/description-translations/sr@latin.yml
	python3 app/bibleview-js/src/lang/check.py
	python3 play/compile_description.py

# Upload only the Play store listing (texts, video, icon, feature graphic) (scripts/release/play-listing.sh; one YubiKey touch).
release-listing:
	@case "$(DRY_RUN)" in ""|1) ;; *) echo "release-listing: DRY_RUN must be empty or 1 (got '$(DRY_RUN)')" >&2; exit 1;; esac
	@scripts/release/play-listing.sh $(if $(DRY_RUN),--dry-run)

test:
	ls $(TMP)
	echo $(TMP)
	echo $(TMP)
	ls $(TMP)

instrumented-tests:
	./gradlew emulatorStandardGoogleplayDebugAndroidTest

install-debug:
	@echo "Assembling standard github debug APK..."
	./gradlew assembleStandardGithubDebug
	@echo "Installing APK to connected device..."
	adb install -r app/build/outputs/apk/standardGithub/debug/app-standard-github-debug.apk
	@echo "✓ Installed"

install-prod:
	@echo "Assembling standard github release APK (signing via keystore.properties.gpg)..."
	./gradlew -Pandbible.sign=true assembleStandardGithubRelease
	@echo "Installing APK to connected device..."
	adb install -r app/build/outputs/apk/standardGithub/release/app-standard-github-release.apk
	@echo "✓ Installed"

fdroid-release:
	@VERSION_NAME=$$(bash -c '. scripts/lib-version.sh; version_name'); \
	if [ -z "$$VERSION_NAME" ]; then echo "fdroid-release: could not read the version from version.properties" >&2; exit 1; fi; \
	TAG="v$$VERSION_NAME-fdroid"; \
	echo "Creating F-Droid tag: $$TAG"; \
	git tag -a "$$TAG" -m "F-Droid release $$VERSION_NAME"; \
	echo "Pushing tag to GitHub..."; \
	git push origin "$$TAG"; \
	echo "Done: $$TAG"

bundle:
	@echo "Building Google Play AAB bundle (signing via keystore.properties.gpg)..."
	./gradlew -Pandbible.sign=true bundleStandardGoogleplayRelease
	@echo "✓ AAB: app/build/outputs/bundle/standardGoogleplayRelease/app-standard-googleplay-release.aab"

accrescent:
	@echo "Building Accrescent APK set (signing via keystore.properties.gpg)..."
	./gradlew -Pandbible.sign=true buildApksStandardAccrescentRelease
	@mkdir -p app/standardAccrescent/release
	@cp app/build/outputs/apkset/standardAccrescentRelease/app-standardAccrescentRelease.apks app/standardAccrescent/release/
	@cp app/build/outputs/mapping/standardAccrescentRelease/mapping.txt app/standardAccrescent/release/mapping.txt
	@scripts/archive-r8-mappings.sh standardAccrescentRelease
	@echo "✓ APK set: app/standardAccrescent/release/app-standardAccrescentRelease.apks"
	@echo "✓ R8 mapping archived (above) and copied to app/standardAccrescent/release/mapping.txt (docs/r8-obfuscation.md)"

accrescent-debug:
	@echo "Building Accrescent Debug APK set (signing via keystore.properties.gpg)..."
	./gradlew -Pandbible.sign=true buildApksStandardAccrescentDebug
	@mkdir -p app/standardAccrescent/debug
	@cp app/build/outputs/apkset/standardAccrescentDebug/app-standardAccrescentDebug.apks app/standardAccrescent/debug/
	@echo "✓ APK set: app/standardAccrescent/debug/app-standardAccrescentDebug.apks"

# make push [DRY_RUN=1]: push the current branch, publishing our own submodules (kotlin-sword, goldens, superpowers, media,
# kdom, store screenshots, private videos, private strongs-tagger, private knowledge graph)
# first so no pushed gitlink points at an unpublished commit. Each submodule pushes the commit
# HEAD's gitlink names to the superproject's branch name (fast-forward only), plus any gitlink of an intermediate
# pushed commit that no origin branch contains (to gitlink/<sha>). Details: scripts/push.sh (tested by scripts/test-push.sh).
PUSH_SUBMODULES := kotlin-sword app/src/test/roborazzi docs/superpowers website/media website/video kdom store-screenshots tools/strongs-tagger tools/knowledge-graph

# andbible.org (website/): build into website/_site, then check it. CI runs both.
site:
	cd website && uv run python -m sitegen.build

site-check:
	cd website && uv run python -m sitegen.app_toc --check && uv run python -m sitegen.check && uv run pytest

# Fetch missing local YouTube thumbnails into website/media/videos/. Pass options with THUMBS_ARGS:
#   make site-thumbs THUMBS_ARGS="--refresh <id-or-url> ..."   re-download after changing a thumbnail on YouTube
#   make site-thumbs THUMBS_ARGS="--all"                       re-download every video
#   make site-thumbs THUMBS_ARGS="--all --dry-run"             only list what would be fetched
site-thumbs:
	cd website && uv run python -m sitegen.thumbnails $(THUMBS_ARGS)

# Preview the built site at http://localhost:8000/
site-serve:
	cd website/_site && python3 -m http.server 8000

push:
	@scripts/push.sh $(if $(DRY_RUN),--dry-run,) $(PUSH_SUBMODULES)

# Release pipeline (I4c-1)
# One-touch internal release of the clean HEAD: Google Play internal + TestFlight internal in parallel, one YubiKey touch
# (scripts/release/release-internal.sh, skill .claude/skills/release).
#   make release-internal [PLATFORM=android|ios|both] [DEST=upload|export] [DRY_RUN=1]
# DEST=export builds and checks both artifacts but uploads nothing. make testflight = PLATFORM=ios.
release-internal:
	@case "$(PLATFORM)" in ""|android|ios|both) ;; *) echo "release-internal: PLATFORM must be android, ios or both (got '$(PLATFORM)')" >&2; exit 1;; esac
	@case "$(DEST)" in ""|upload|export) ;; *) echo "release-internal: DEST must be empty, upload or export (got '$(DEST)')" >&2; exit 1;; esac
	@scripts/release/release-internal.sh --platform $(or $(PLATFORM),both) $(if $(filter export,$(DEST)),--export-only,) $(if $(DRY_RUN),--dry-run,)

testflight:
	@case "$(DEST)" in ""|upload|export) ;; *) echo "testflight: DEST must be empty, upload or export (got '$(DEST)')" >&2; exit 1;; esac
	@scripts/release/release-internal.sh --platform ios $(if $(filter export,$(DEST)),--export-only,) $(if $(DRY_RUN),--dry-run,)

# Store promotion of an uploaded build (scripts/release/release-stores.sh, spec 7.2-7.4):
#   make release-promote TO=beta|production [PLATFORM=android|ios|both] [HOLD=1] [FROM=internal] [ROLLOUT=<f>] [SCREENSHOTS=keep|all] [DRY_RUN=1]
#   make release-publish [PLATFORM=android|ios|both] [ROLLOUT=<f>] [DRY_RUN=1]
# HOLD, DRY_RUN accept only 1; ROLLOUT is a fraction above 0 and up to 1.0.
#   make release-status [PLATFORM=android|ios|both]
release-promote:
	@case "$(TO)" in beta|production) ;; *) echo "release-promote: TO must be beta or production (got '$(TO)')" >&2; exit 1;; esac
	@case "$(PLATFORM)" in ""|android|ios|both) ;; *) echo "release-promote: PLATFORM must be android, ios or both (got '$(PLATFORM)')" >&2; exit 1;; esac
	@case "$(FROM)" in ""|internal) ;; *) echo "release-promote: FROM must be empty or internal (got '$(FROM)')" >&2; exit 1;; esac
	@case "$(SCREENSHOTS)" in ""|keep|all) ;; *) echo "release-promote: SCREENSHOTS must be empty, keep or all (got '$(SCREENSHOTS)')" >&2; exit 1;; esac
	@case "$(HOLD)" in ""|1) ;; *) echo "release-promote: HOLD must be empty or 1 (got '$(HOLD)')" >&2; exit 1;; esac
	@case "$(DRY_RUN)" in ""|1) ;; *) echo "release-promote: DRY_RUN must be empty or 1 (got '$(DRY_RUN)')" >&2; exit 1;; esac
	@case "$(ROLLOUT)" in ""|1|1.0|0.[0-9]*|.[0-9]*) ;; *) echo "release-promote: ROLLOUT must be a fraction above 0 and up to 1.0 (got '$(ROLLOUT)')" >&2; exit 1;; esac
	@scripts/release/release-stores.sh promote --to $(TO) --platform $(or $(PLATFORM),both) $(if $(HOLD),--hold,) $(if $(FROM),--from $(FROM),) $(if $(ROLLOUT),--rollout $(ROLLOUT),) $(if $(SCREENSHOTS),--screenshots $(SCREENSHOTS),) $(if $(DRY_RUN),--dry-run,)

release-publish:
	@case "$(PLATFORM)" in ""|android|ios|both) ;; *) echo "release-publish: PLATFORM must be android, ios or both (got '$(PLATFORM)')" >&2; exit 1;; esac
	@case "$(DRY_RUN)" in ""|1) ;; *) echo "release-publish: DRY_RUN must be empty or 1 (got '$(DRY_RUN)')" >&2; exit 1;; esac
	@case "$(ROLLOUT)" in ""|1|1.0|0.[0-9]*|.[0-9]*) ;; *) echo "release-publish: ROLLOUT must be a fraction above 0 and up to 1.0 (got '$(ROLLOUT)')" >&2; exit 1;; esac
	@scripts/release/release-stores.sh publish --platform $(or $(PLATFORM),both) $(if $(ROLLOUT),--rollout $(ROLLOUT),) $(if $(DRY_RUN),--dry-run,)

release-status:
	@case "$(PLATFORM)" in ""|android|ios|both) ;; *) echo "release-status: PLATFORM must be android, ios or both (got '$(PLATFORM)')" >&2; exit 1;; esac
	@scripts/release/release-stores.sh status --platform $(or $(PLATFORM),both)

# Render the App Store listing from play/ and validate all store texts for a production release
# (skill release commits the result; spec 7.1). Exit status is the validator's.
release-texts:
	@python3 play/compile_appstore.py
	@python3 scripts/release/check-store-texts.py --mode production

.PHONY: release-texts bump-version github-release github-release-beta github-release-test tx-push tx-pull release-listing test instrumented-tests install-debug install-prod fdroid-release bundle accrescent accrescent-debug site site-check site-thumbs site-serve push testflight release-internal release-promote release-publish release-status
