# Build environment for Anthropic's OSS Scanner (https://github.com/anthropics/oss-scanner).
#
# The scanner clones this repository without submodules, builds this file with network access (45 minutes at most,
# 16 CPUs, 64 GB) and then audits the finished image offline on a smaller machine (2 CPUs, 8 GB). Everything the
# builds and the tests need is therefore fetched here. See threat_model.md for how to run things in the image.
FROM ubuntu:24.04

ENV DEBIAN_FRONTEND=noninteractive \
    LANG=C.UTF-8 \
    LC_ALL=C.UTF-8
RUN apt-get update && apt-get install -y --no-install-recommends \
      ca-certificates curl git unzip xz-utils python3 openjdk-17-jdk-headless \
      fontconfig libfreetype6 libgl1 libx11-6 libxext6 libxi6 libxrender1 libxtst6 dbus-daemon \
    && rm -rf /var/lib/apt/lists/*
ENV JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64

# Node.js builds and tests the BibleView front end (app/bibleview-js).
ARG NODE_VERSION=24.24.0
ARG NODE_SHA256=e18f625c59096773a08eabc889e41a9b44a265478ca3ad36441b66f8216dde17
RUN curl --proto '=https' --tlsv1.2 -fsSL --retry 3 -o /tmp/node.tar.xz \
      "https://nodejs.org/dist/v${NODE_VERSION}/node-v${NODE_VERSION}-linux-x64.tar.xz" \
    && echo "${NODE_SHA256}  /tmp/node.tar.xz" | sha256sum -c - \
    && tar -xJf /tmp/node.tar.xz -C /usr/local --strip-components=1 --no-same-owner \
    && rm /tmp/node.tar.xz

ARG ANDROID_TOOLS=14742923
ARG ANDROID_TOOLS_SHA256=04453066b540409d975c676d781da1477479dde3761310f1a7eb92a1dfb15af7
ENV ANDROID_HOME=/opt/android-sdk
ENV PATH="${PATH}:${ANDROID_HOME}/cmdline-tools/latest/bin:${ANDROID_HOME}/platform-tools"
RUN curl --proto '=https' --tlsv1.2 -fsSL --retry 3 -o /tmp/tools.zip \
      "https://dl.google.com/android/repository/commandlinetools-linux-${ANDROID_TOOLS}_latest.zip" \
    && echo "${ANDROID_TOOLS_SHA256}  /tmp/tools.zip" | sha256sum -c - \
    && mkdir -p "${ANDROID_HOME}/cmdline-tools" \
    && unzip -q /tmp/tools.zip -d "${ANDROID_HOME}/cmdline-tools" \
    && mv "${ANDROID_HOME}/cmdline-tools/cmdline-tools" "${ANDROID_HOME}/cmdline-tools/latest" \
    && rm /tmp/tools.zip \
    && yes | sdkmanager --licenses > /dev/null \
    && sdkmanager "platform-tools" "platforms;android-36" "build-tools;36.0.0" > /dev/null

# npm runs again whenever its Gradle task is out of date; let it use the cache filled below.
ENV npm_config_prefer_offline=true npm_config_audit=false npm_config_fund=false npm_config_update_notifier=false

# scanner contract: the checkout lives inside the image, at /src
COPY . /src
WORKDIR /src

# kotlin-sword (SWORD module handling) and kdom (XML parser) are part of the audited code. The other submodules hold
# screenshots, website media and private planning notes, and are not needed.
RUN git submodule update --init kotlin-sword kdom

# BibleView front end: dependencies, bundle and tests.
RUN cd app/bibleview-js && npm ci && npm run build-debug \
    && (npm run test:ci || echo "WARNING: BibleView tests reported failures")

# The Android app (standard flavour, debug) and the shared modules, with their unit tests. No APK is packaged: the audit
# machine has no emulator, and the tests run on the JVM. The options use the large build machine, because a build on
# the audit machine's settings (below) does not fit in 45 minutes.
ENV BUILD_OPTS="--no-daemon --console=plain --parallel -Pkotlin.compiler.execution.strategy=in-process"
RUN ./gradlew $BUILD_OPTS "-Dorg.gradle.jvmargs=-Xmx10g -Dfile.encoding=UTF-8" \
      :app:compileStandardGithubDebugUnitTestSources \
      :kotlin-sword:jvmTestClasses :kdom:jvmTestClasses \
      :sharedCore:jvmTestClasses :sharedData:jvmTestClasses :sharedLogic:jvmTestClasses

# Smoke tests: they resolve the test runtimes, and the app's classes make Robolectric download the Android
# framework jars it needs. A failing test does not abort the build.
RUN ./gradlew $BUILD_OPTS "-Dorg.gradle.jvmargs=-Xmx10g -Dfile.encoding=UTF-8" --continue \
      -PtestForks=1 -PtestHeap=2g \
      :kdom:jvmTest \
      :kotlin-sword:jvmTest --tests '*SwordArchive*' \
      :sharedCore:jvmTest --tests '*ExternalLinkPolicy*' \
      :sharedLogic:jvmTest --tests '*PinPolicyTest' \
      :app:testStandardGithubDebugUnitTest \
        --tests 'net.bible.service.common.SafeZipPathsTest' \
        --tests 'net.bible.service.common.ArchiveUtilsTest' \
        --tests 'net.bible.service.cloudsync.webdav.PinnedTrustTest' \
        --tests 'net.bible.android.view.compose.SystemDynamicColorsTest' \
    || echo "WARNING: the smoke tests reported failures"

# Settings for the audit machine (2 CPUs, 8 GB, no network). User-level properties win over the repository's: the Kotlin
# compiler runs inside the Gradle daemon and tests run in one JVM. Every later build is offline, so that none stalls on a
# repository lookup.
RUN mkdir -p /root/.gradle/init.d \
    && printf '%s\n' \
      'org.gradle.jvmargs=-Xmx4g -Dfile.encoding=UTF-8' \
      'org.gradle.workers.max=2' \
      'kotlin.compiler.execution.strategy=in-process' \
      'testForks=1' \
      'testHeap=2g' \
      > /root/.gradle/gradle.properties \
    && echo 'gradle.startParameter.offline = true' > /root/.gradle/init.d/offline.gradle
