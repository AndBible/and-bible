<!--
  - Copyright (c) 2020-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
  -
  - This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
  -
  - AndBible is free software: you can redistribute it and/or modify it under the
  - terms of the GNU General Public License as published by the Free Software Foundation,
  - either version 3 of the License, or (at your option) any later version.
  -
  - AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
  - without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
  - See the GNU General Public License for more details.
  -
  - You should have received a copy of the GNU General Public License along with AndBible.
  - If not, see http://www.gnu.org/licenses/.
  -->

<template>
  <div
      @click="ambiguousSelection?.handle"
      :class="bibleViewRootClasses(appSettings)"
      :style="topStyle"
      :dir="direction"
  >
    <div class="background"/>
    <div v-if="backgroundImageStyle" class="background-image" :style="backgroundImageStyle"/>
    <div :style="`height:${calculatedConfig.topOffset}px`"/>
    <div :style="modalStyle" id="modals"/>
    <template v-if="mounted">
      <BookmarkModal/>
      <AmbiguousSelection ref="ambiguousSelection"/>
    </template>
    <ErrorBox v-if="appSettings.errorBox"/>
    <div class="window-id" v-if="appSettings.errorBox">{{appSettings.windowId}}</div>
    <DevelopmentMode :current-verse="currentVerse" v-if="config.developmentMode"/>
    <div v-if="calculatedConfig.topMargin > 0" class="top-margin" :style="`height: ${calculatedConfig.topOffset}px;`"/>
    <div v-if="appSettings.hasActiveIndicator" :style="{'--corner-bottom-offset': cornerBottomOffset}">
      <div class="top-left-corner"/>
      <div class="top-right-corner"/>
      <div class="bottom-left-corner"/>
      <div class="bottom-right-corner"/>
    </div>
    <div id="top"/>
    <ChapterNavigationButtons
      v-if="showChapterNavButtons"
      position="top"
      :loading="loadingAtTop"
      @load-more="loadTextAtTop"
      @navigate-prev="android.goToPreviousChapter"
      @navigate-next="android.goToNextChapter"
    />
    <div class="loading" v-if="isLoading">
      <LoadingSpinner/>
    </div>
    <div id="content" ref="topElement" :style="contentStyle">
      <div style="position: absolute; top: -5000px;" v-if="documents.length === 0">Invisible element to make fonts load properly</div>
      <DocumentBroker v-for="document in documents" :key="document.id" :document="document"/>
      <div class="infinite-scroll-loading" v-if="loadingAtEnd">
        <LoadingSpinner small/>
      </div>
    </div>
    <template v-if="!modalOpen && !isDesktopHost">
      <div class="prev-page-button" @click.stop="tapPageTurn(true)" :style="{width: `${calculatedConfig.marginLeft}px`}"/>
      <div class="next-page-button" @click.stop="tapPageTurn(false)" :style="{width: `${calculatedConfig.marginRight}px`}" />
    </template>
    <div class="pagenumber"
         :style="{bottom: pageNumberBottom}"
         v-if="config.showPageNumber"
    >
      <div class="pagenumber-text">
        {{ pageNumber }}/{{ pageCount }}
      </div>
    </div>
    <OverlayScrollbar v-if="isIosHost" :top-inset="appSettings.topOffset" :bottom-inset="appSettings.bottomOffset"/>
    <ReadingProgress v-if="config.showReadingProgress" :text="progressText" :bottom="readingProgressBottom"/>
    <template v-if="appSettings.einkMode && config.scrollHelperLines && config.pageScrollAmount < 100">
      <div
          v-for="pos in helperLinePositions"
          :key="pos"
          class="scroll-helper-line"
          :class="helperLineClass"
          :style="{top: `${pos}px`}"
      />
    </template>
    <div v-if="appSettings.einkMode && config.showPageButtons" class="page-buttons" :style="{bottom: `${(appSettings.isBottomWindow ? appSettings.bottomOffset : 0) + 12}px`}">
      <button class="page-button" @click.stop="tapPageTurn(true)">
        <FontAwesomeIcon :icon="faChevronUp"/>
      </button>
      <button class="page-button" @click.stop="tapPageTurn(false)">
        <FontAwesomeIcon :icon="faChevronDown"/>
      </button>
    </div>
    <!-- A press here while a note is edited must not take the focus from the text: the toolbar can be right above, or
         partly below after a scroll (#4398). -->
    <div
        v-if="appSettings.isBottomWindow"
        @touchmove.stop.prevent
        @mousedown="isEditing && $event.preventDefault()"
        :style="{height: `${appSettings.bottomOffset}px`}"
        class="bottom-touch-block"
    />
    <!-- Against scrolling by a swipe to the home screen. Not while editing, with or without the keyboard: this would
         cover the lower end of the editor, whose toolbar would lose its taps to the page (#4398, #4416). For the same
         reason it lies below an open dialog. -->
    <div
        v-if="appSettings.isBottomWindow && !appSettings.bottomOffset && !isEditing"
        @touchmove.stop.prevent
        class="invisible-bottom-touch-block"
        :class="{underDialogs: modalOpen}"
    />
    <ChapterNavigationButtons
      v-if="showChapterNavButtons"
      position="bottom"
      :loading="loadingAtEnd"
      :reached-end="reachedEnd"
      @load-more="loadTextAtEnd"
      @navigate-prev="android.goToPreviousChapter"
      @navigate-next="android.goToNextChapter"
    />
    <div id="bottom" ref="bottomElement"/>
  </div>
</template>
<script lang="ts" setup>
import DocumentBroker from "@/components/documents/DocumentBroker.vue";
import {FontAwesomeIcon} from "@fortawesome/vue-fontawesome";
import {faChevronUp, faChevronDown} from "@fortawesome/free-solid-svg-icons";
import {computed, nextTick, onMounted, onUnmounted, provide, reactive, ref, Ref, shallowRef, watch} from "vue";
import {testBookmarkLabels, testData} from "@/testdata";
import {useInfiniteScroll} from "@/composables/infinite-scroll";
import {useGlobalBookmarks} from "@/composables/bookmarks";
import {useChangesWhileLoading} from "@/composables/changes-while-loading";
import {setupEventBusListener} from "@/eventbus";
import {useScroll} from "@/composables/scroll";
import {useTapPageTurns} from "@/composables/tap-page-turns";
import {clearLog, useAndroid} from "@/composables/android";
import {cssFontFamily, Deferred, setupWindowEventListener, waitNextAnimationFrame, setupDocumentEventListener} from "@/utils";
import ErrorBox from "@/components/ErrorBox.vue";
import BookmarkModal from "@/components/modals/BookmarkModal.vue";
import DevelopmentMode from "@/components/DevelopmentMode.vue";
import Color from "color";
import {useStrings} from "@/composables/strings";
import {
    androidKey,
    appSettingsKey,
    calculatedConfigKey,
    configKey,
    customCssKey,
    customFeaturesKey,
    footnoteCountKey,
    globalBookmarksKey,
    keyboardKey,
    memorizationKey,
    modalKey,
    scrollKey,
    stringsKey,
    ordinalHighlightKey
} from "@/types/constants";
import {useKeyboard} from "@/composables/keyboard";
import {useMemorization} from "@/composables/memorization";
import {useVerseNotifier} from "@/composables/verse-notifier";
import {useAddonFonts} from "@/composables/addon-fonts";
import {useBoldShadow} from "@/composables/bold-shadow";
import {useFontAwesome} from "@/composables/fontawesome";
import {bibleViewRootClasses, black, useConfig, white} from "@/composables/config";
import {
    calcActiveCornerBottomOffset,
    calcHelperLinePositions,
    calcMaxScrollY,
    calcPageScrollDistance,
    calcRelativePageNumbers,
} from "@/composables/page-scroll";
import {useOrdinalHighlight} from "@/composables/ordinal-highlight";
import {useModal} from "@/composables/modal";
import {useOwnGestures} from "@/composables/own-gestures";
import {useCustomCss} from "@/composables/custom-css";
import {useCustomFeatures} from "@/composables/features";
import {useSharing} from "@/composables/sharing";
import {AnyDocument, BibleViewDocumentType} from "@/types/documents";
import AmbiguousSelection from "@/components/modals/AmbiguousSelection.vue";
import ChapterNavigationButtons from "@/components/ChapterNavigationButtons.vue";
import LoadingSpinner from "@/components/LoadingSpinner.vue";
import ReadingProgress from "@/components/ReadingProgress.vue";
import OverlayScrollbar from "@/components/OverlayScrollbar.vue";
import {ProgressDoc, useReadingProgress} from "@/composables/use-reading-progress";
import {backgroundImageLayer} from "@/code/background-image";
import {adoptDocumentGeneration} from "@/bridge/document-generation";

const isDesktopHost = document.documentElement.classList.contains("desktop-host");
const isIosHost = document.documentElement.classList.contains("ios-host");
console.log("BibleView setup");
useAddonFonts();
useFontAwesome();
const documents: AnyDocument[] = reactive([]);
const documentType = computed<BibleViewDocumentType>(() => {
    if (documents.length < 1) {
        return "none";
    }
    return documents[0].type;
});
const {config, appSettings, calculatedConfig} = useConfig(documentType);


const lineHeight = computed(() => {
    // Update also when font settings etc are changed
    config.fontSize; config.fontFamily; config.lineSpacing;
    if (!mounted.value || !topElement.value) return 1;
    return parseFloat(window.getComputedStyle(topElement.value).getPropertyValue('line-height'));
});

const strings = useStrings();
window.bibleViewDebug.documents = documents;
const topElement = shallowRef<HTMLElement | null>(null);
const bottomElement = shallowRef<HTMLElement | null>(null);
const documentPromise: Ref<Promise<void> | null> = ref(null);
const verseHighlight = useOrdinalHighlight();
provide(ordinalHighlightKey, verseHighlight);
const {resetHighlights} = verseHighlight;

const customCss = useCustomCss();
provide(customCssKey, customCss);

const scroll = useScroll(config, appSettings, calculatedConfig, verseHighlight, documentPromise, documents);
const {doScrolling, scrollY} = scroll;
provide(scrollKey, scroll);
const globalBookmarks = useGlobalBookmarks(config);
const changesWhileLoading = useChangesWhileLoading(globalBookmarks.bookmarkMap);
const android = useAndroid(globalBookmarks, config);
const modal = useModal(android);
provide(modalKey, modal);
const keyboard = useKeyboard(android, scroll, lineHeight, scrollToTextEnd);
provide(keyboardKey, keyboard);
const {isEditing} = keyboard;

let footNoteCount = 0;

function getFootNoteCount() {
    return footNoteCount++;
}

provide(footnoteCountKey, {getFootNoteCount});

const {closeModals, modalOpen, blockingModalOpen} = modal;

const mounted = ref(false);

// End of the text and viewport height, measured for the page-number overlay.
// #bottom sits right after the text and carries a tall padding so the reader can
// scroll past the last line, so its offsetTop — not scrollHeight — is where the
// content actually ends. Kept fresh by a ResizeObserver so the numbers also
// follow infinite-scroll loading, font/margin changes and rotation.
const contentEnd = ref(0);
const viewportHeight = ref(0);
let contentResizeObserver: ResizeObserver | null = null;

function updateContentMetrics() {
    contentEnd.value = bottomElement.value?.offsetTop ?? document.documentElement.scrollHeight;
    viewportHeight.value = window.innerHeight;
}

const maxScrollY = computed(() =>
    calcMaxScrollY(contentEnd.value, viewportHeight.value, appSettings.bottomOffset)
);

onMounted(() => {
    mounted.value = true;
    updateContentMetrics();
    contentResizeObserver = new ResizeObserver(updateContentMetrics);
    contentResizeObserver.observe(document.documentElement);
    console.log("BibleView mounted");
})
onUnmounted(() => {
    mounted.value = false;
    contentResizeObserver?.disconnect();
    contentResizeObserver = null;
})

const {currentVerse, currentKey, updateCurrentVerse} = useVerseNotifier(calculatedConfig, android, scroll, lineHeight);
const {progressText} = useReadingProgress(config, documents as ProgressDoc[], currentVerse, currentKey, calculatedConfig, topElement, strings);

const customFeatures = useCustomFeatures(android);
provide(customFeaturesKey, customFeatures);

const {
    documentsCleared,
    addMoreAtEnd,
    loadingAtEnd,
    loadingAtTop,
    loadTextAtTop,
    loadTextAtEnd,
    documentSupportsChapterNavigation,
    infiniteScrollIsEnabled,
    reachedEnd,
    reachedStart,
} = useInfiniteScroll(android, documents, config);

// Where the reader pressed last: with nothing focused, as after a click on plain text, the browser's scrolling keys
// still go to the box that was clicked.
let lastPressed: EventTarget | null = null;
setupDocumentEventListener("pointerdown", (event: PointerEvent) => {
    lastPressed = event.target;
}, {capture: true, passive: true});

/**
 * Whether [node] is in a list of a dialog that has room below: the browser's End then scrolls that list. A list at its
 * end passes the key on to the page.
 */
function hasDialogBoxRoomBelow(node: EventTarget | null): boolean {
    if (!(node instanceof Element) || !node.closest("#modals")) return false;
    for (let el: Element | null = node; el && el.id !== "modals"; el = el.parentElement) {
        const {overflowY} = getComputedStyle(el);
        // Zoomed, a box at its end can be a fraction of a pixel short of it.
        if ((overflowY === "auto" || overflowY === "scroll") && el.scrollHeight - el.clientHeight - el.scrollTop >= 1) {
            return true;
        }
    }
    return false;
}

/**
 * The End key: the end of the text at the bottom of the view, not the end of the page (#4445). Also beside a dialog that
 * does not block the page, such as the verse menu that a click on a verse opens: it stays open, as with Page Down.
 * Returns false when the key is for the browser.
 */
function scrollToTextEnd(target: EventTarget | null): boolean {
    const pressed = target === document.body ? lastPressed : target;
    if (hasDialogBoxRoomBelow(pressed)) return false;
    // Behind a blocking dialog the page stays where it is, and so it does beside an open editor: in its text the key never
    // comes here, and with the focus elsewhere the browser would show the empty space.
    if (blockingModalOpen.value || isEditing.value) return true;
    updateContentMetrics();
    doScrolling(maxScrollY.value, 0);
    // A chapter shorter than the view leaves nothing to scroll, so no scroll event would load the next one.
    addMoreAtEnd();
    return true;
}

const showChapterNavButtons = computed(() => {
    return documentSupportsChapterNavigation.value && !infiniteScrollIsEnabled.value;
});
const loadingCount = ref(0);
let documentGeneration = 0;

function addDocuments(...docs: AnyDocument[]) {
    const generation = documentGeneration;
    changesWhileLoading.loadStarted();
    async function insertDocuments() {
        console.log("doAddDocuments, start")
        loadingCount.value++;
        await document.fonts.ready;
        await nextTick();
        // 2 animation frames seem to make sure that loading indicator is visible.
        await waitNextAnimationFrame();
        await waitNextAnimationFrame();
        // A sync/navigation can clear the view while this insertion waits for fonts or frames.
        if (generation !== documentGeneration) return;
        documents.push(...docs);
        await nextTick();
    }
    async function doAddDocuments() {
        try {
            await insertDocuments();
        } finally {
            if (generation === documentGeneration) changesWhileLoading.loadFinished();
        }
        if (generation !== documentGeneration) return;
        await Promise.all(customCss.customCssPromises);
        await waitNextAnimationFrame();
        if (generation !== documentGeneration) return;
        loadingCount.value--;
        if(loadingCount.value < 0) {
            loadingCount.value = 0;
        }
        console.log(`doAddDocuments, finish, loadingCount: ${loadingCount.value}`)
    }

    documentPromise.value = doAddDocuments()
}

setupEventBusListener("config_changed", async (deferred: Deferred) => {
    // A navigation suppresses scroll notifications, so currentVerse can still name the
    // previous viewport. Measure before reflow, including a position partway through a verse.
    updateCurrentVerse(true);
    const anchorId = `o-${currentVerse.value}`;
    const top = document.getElementById(anchorId)?.getBoundingClientRect().top;
    const generation = documentGeneration;
    await deferred.wait();
    if (generation !== documentGeneration) return;
    const reflowedAnchor = document.getElementById(anchorId);
    // Settings that do not move the text (colours) must not cause a scroll.
    const delta = top !== undefined && reflowedAnchor ? reflowedAnchor.getBoundingClientRect().top - top : 0;
    if (Math.abs(delta) >= 0.5) doScrolling(window.scrollY + delta, 0);
    // Also without a verse, as in a dictionary entry: the new layout moved the text without a scroll (#4458).
    else scroll.updateReadingPosition();
})

setupEventBusListener("clear_document", function clearDocument(nativeDocumentGeneration?: number) {
    documentGeneration++;
    loadingCount.value = 0;
    footNoteCount = 0;
    documentsCleared();
    resetHighlights();
    closeModals();
    clearLog();
    changesWhileLoading.documentsCleared();
    globalBookmarks.clearBookmarks();
    documents.splice(0)
    // Calls about the old content keep its generation until it has left the DOM (#3975). Then native learns that the
    // page shows the new document: it admits link navigations (which carry no generation) only from such a page.
    adoptDocumentGeneration(nativeDocumentGeneration).then(() => android.documentShown(nativeDocumentGeneration ?? 0));
    scroll.scrollToId("top", {now: true});
});

setupEventBusListener("add_documents", addDocuments);
setupWindowEventListener("error", (e) => {
    console.error("Error caught", e.message, `on ${e.filename}:${e.colno}`);
});

if (config.developmentMode) {
    console.log("populating test data");
    globalBookmarks.updateBookmarkLabels(testBookmarkLabels)
    addDocuments(...testData)
}

let titlePrefix = ""
setupEventBusListener("set_title", function setTitle(title: string) {
    titlePrefix = title;
});

watch(documents, () => {
    if (documents.length > 0) {
        const id = documents[0].id;
        const type = documents[0].type;
        document.title = `${titlePrefix}/${type}/${id} (${process.env.NODE_ENV})`
    }
})

provide(globalBookmarksKey, globalBookmarks);
provide(configKey, config);
provide(appSettingsKey, appSettings);
provide(calculatedConfigKey, calculatedConfig);

provide(stringsKey, strings);
provide(androidKey, android);

const memorization = useMemorization(config);
provide(memorizationKey, memorization);

const ambiguousSelection = ref<InstanceType<typeof AmbiguousSelection> | null>(null);

const backgroundImageStyle = computed(() => {
    const layer = backgroundImageLayer(config.colors, {
        nightMode: appSettings.nightMode,
        monochromeMode: appSettings.monochromeMode,
        einkMode: appSettings.einkMode,
    });
    if (layer === null) return null;
    return `background-image: url('${layer.url}'); opacity: ${layer.opacity};`;
});

const boldShadow = useBoldShadow(config);

const contentStyle = computed(() => {
    const nightColor = appSettings.monochromeMode? white: config.colors.nightTextColor;
    const dayColor = appSettings.monochromeMode ? black: config.colors.dayTextColor;
    const textColor = Color(appSettings.nightMode ? nightColor : dayColor);

    let style = `
          box-sizing: border-box;
          max-width: ${config.marginSize.maxWidth}mm;
          margin-left: auto;
          margin-right: auto;
          color: ${textColor.hsl().string()};
          hyphens: ${config.hyphenation ? "auto" : "none"};
          line-height: ${config.lineSpacing / 10}em;
          text-align: ${config.justifyText ? "justify" : "start"};
          font-family: ${cssFontFamily(config.fontFamily)};
          --font-bold-shadow: ${boldShadow.value};
          --bold-shadow: ${boldShadow.value};
          font-size: ${config.fontSize*appSettings.fontSizeMultiplier}px;
          --font-size: ${config.fontSize*appSettings.fontSizeMultiplier}px;
          `;
    if (config.marginSize.marginLeft || config.marginSize.marginRight) {
        style += `
            padding-left: ${config.marginSize.marginLeft}mm;
            padding-right: ${config.marginSize.marginRight}mm;
          `;
    }
    return style;
});

const modalStyle = computed(() => {
    return `
          --bottom-offset: ${appSettings.bottomOffset}px;
          --top-offset: ${appSettings.topOffset}px;
          --font-size:${config.fontSize*appSettings.fontSizeMultiplier}px;
          --font-family:${cssFontFamily(config.fontFamily)};
          --font-bold-shadow:${boldShadow.value};`
});

const topStyle = computed(() => {
    const nightTextColor = appSettings.monochromeMode? white: config.colors.nightTextColor;
    const dayTextColor = appSettings.monochromeMode ? black: config.colors.dayTextColor;

    const nightBackgroundColor = appSettings.monochromeMode ? black : config.colors.nightBackground;
    const dayBackgroundColor = appSettings.monochromeMode? white : config.colors.dayBackground;

    const backgroundColor = Color(appSettings.nightMode ? nightBackgroundColor : dayBackgroundColor);
    const noiseOpacity = appSettings.nightMode ? config.colors.nightNoise : config.colors.dayNoise;
    const textColor = Color(appSettings.nightMode ? nightTextColor : dayTextColor);
    let verseNumberColor: string;
    if (appSettings.monochromeMode) {
        verseNumberColor = textColor.hsl().string();
    } else {
        verseNumberColor = appSettings.nightMode ?
            textColor.fade(0.2).hsl().string() :
            textColor.fade(0.5).hsl().string();
    }

    return `
          --bottom-offset: ${appSettings.bottomOffset}px;
          --top-offset: ${appSettings.topOffset}px;
          --noise-opacity: ${noiseOpacity / 100};
          --text-max-width: ${config.marginSize.maxWidth}mm;
          --text-color: ${textColor.hsl().string()};
          --text-color-h: ${textColor.hsl().array()[0]};
          --text-color-s: ${textColor.hsl().array()[1]}%;
          --text-color-l: ${textColor.hsl().array()[2]}%;
          --verse-number-color: ${verseNumberColor};
          --background-color: ${backgroundColor.hsl().string()};
          `;
});

setupEventBusListener("adjust_loading_count", (a: number) => {
    loadingCount.value += a;
    if (loadingCount.value < 0) {
        console.error("Loading count now below zero, setting to 0", loadingCount.value);
        loadingCount.value = 0;
    }
    // Clear error documents when loading starts to avoid spinner on top of old error
    // Only clear if first document is an error - preserve normal content during reload
    if (a > 0 && documents.length > 0 && documents[0].type === "error") {
        documents.splice(0);
    }
});

setupEventBusListener("reset_loading_count", () => {
    loadingCount.value = 0;
});

const isLoading = computed(() => documents.length === 0 || loadingCount.value > 0);
const scrollAmount = computed(() =>
    calcPageScrollDistance(
        calculatedConfig.value.pageHeight,
        calculatedConfig.value.topMargin,
        config.pageScrollAmount,
        lineHeight.value,
    )
)

function scrollUpDown(up = false) {
    doScrolling(window.scrollY + (up ? -scrollAmount.value : scrollAmount.value), 0)
}

// Taps on the margins and page buttons; a double tap (native full screen toggle) undoes them (#4083).
const {tapPageTurn} = useTapPageTurns(scrollUpDown, y => doScrolling(y, 0));

const helperLinePositions = computed(() =>
    calcHelperLinePositions(
        config.pageScrollAmount,
        calculatedConfig.value.topOffset,
        calculatedConfig.value.pageHeight,
        calculatedConfig.value.topMargin,
    )
);

const helperLineClass = computed(() => {
    switch (config.scrollHelperLineStyle) {
        case 1: return 'helper-line-thin-solid';
        case 2: return 'helper-line-thick-solid';
        default: return 'helper-line-thin-dotted';
    }
});

// The bottom window's bar covers the screen edge, so its bottom corners sit on top of the bar instead.
const cornerBottomOffset = computed(() =>
    `${calcActiveCornerBottomOffset(appSettings.isBottomWindow, appSettings.bottomOffset)}px`
);

const pageNumberBottom = computed(() =>
    appSettings.isBottomWindow && !appSettings.bottomOffset ? '1cm' : `${appSettings.bottomOffset}px`
);

const readingProgressBottom = computed(() => {
    // Same base as the page-number overlay so we clear the window button bar / bottom offset.
    const base = appSettings.isBottomWindow && !appSettings.bottomOffset ? '1cm' : `${appSettings.bottomOffset}px`;
    // Stack above the page-number overlay (~0.7cm tall at the same base) when it is also shown.
    return config.showPageNumber ? `calc(${base} + 0.7cm)` : base;
});

const pageNumbers = computed(() =>
    calcRelativePageNumbers(scrollY.value, maxScrollY.value, scrollAmount.value)
);
const pageNumber = computed(() => pageNumbers.value.current.toFixed(1));
const pageCount = computed(() => pageNumbers.value.total);

// A swipe that native reads as a page turn may have been made in an element with gestures of its own.
const {isOwnSwipe} = useOwnGestures();
setupEventBusListener("scroll_down", (swipeFrom?: {x: number, y: number}) => { if (!isOwnSwipe(swipeFrom)) scrollUpDown(); });
setupEventBusListener("scroll_up", (swipeFrom?: {x: number, y: number}) => { if (!isOwnSwipe(swipeFrom)) scrollUpDown(true); });

useSharing({topElement, android});
const direction = computed(() => appSettings.rightToLeft ? "rtl" : "ltr");

</script>
<style lang="scss">
@use "@/common.scss" as *;

.loading {
  position: fixed;
  left: 50%;
  top: 50%;
  transform: translate(-50%, -50%);
}

.infinite-scroll-loading {
  display: flex;
  justify-content: center;
  padding: 20px 0;
}

.background {
  z-index: -2;
  position: fixed;
  left: 0;
  top: 0;
  right: 0;
  bottom: 0;
  opacity: var(--noise-opacity);
  background-image: url("~@/assets/noise.svg");
}

.background-image {
  z-index: -3;
  position: fixed;
  left: 0;
  top: 0;
  right: 0;
  bottom: 0;
  background-size: cover;
  background-position: center;
  background-repeat: no-repeat;
  pointer-events: none;
}

$borderDistance: 0;

// Active-window corner: the screen corner filled up to a concave quarter circle. The curve is tangent
// to both screen edges, so the paint thins to nothing along them and blends into the edge with no
// angular line end. Paint goes through `color` (currentColor in the gradient) so it follows the theme.
// Colored modes soften the inner edge (--corner-softness > 1); monochrome modes (color e-ink included)
// keep it crisp, since gradients dither badly on e-ink, and smaller, since a hard edge reads larger.
$cornerRadius: 32px;
$cornerRadiusCrisp: 16px;
// Night only (#4154): the tone-30 primary container on a dark (often coloured) workspace is barely
// distinguishable from the page, and on a dense tablet 32 CSS px is a small share of the screen. Night
// therefore uses the brighter primary and larger corners; the light theme keeps its size (bigger
// would distract there).
$cornerRadiusNight: 48px;
$cornerSoftness: 1.4;

.active-window-corner {
  position: fixed;
  z-index: -1;
  width: var(--corner-radius);
  height: var(--corner-radius);
  --corner-radius: #{$cornerRadius};
  --corner-softness: #{$cornerSoftness};

  // Night: the theme's primary (pale tone-80) keeps contrast against a dark or coloured workspace; the
  // primary container (tone-30) nearly vanished there (#4154). Without theme colours (grey-base modes)
  // the pale fallback stays. The monochrome rules below come later and win for radius and colour.
  .night & {
    color: var(--ab-primary, rgba(196, 196, 255, 0.8));
    --corner-radius: #{$cornerRadiusNight};
  }

  color: var(--ab-primary, rgba(0, 0, 255, 0.6));

  .monochrome & {
    color: black;
    --corner-radius: #{$cornerRadiusCrisp};
    --corner-softness: 1;
  }
  .monochrome.night & {
    color: white;
  }
}

// $centre: the circle's centre inside the box (the box corner farthest from the screen corner).
@mixin active-corner($h, $v, $centre) {
  #{$h}: $borderDistance;
  @if $v == bottom {
    // Lifted above the bottom window's bar (0 elsewhere or when the bar is hidden).
    bottom: var(--corner-bottom-offset, $borderDistance);
  } @else {
    #{$v}: $borderDistance;
  }
  background: radial-gradient(circle at $centre, transparent calc(var(--corner-radius) - 0.5px), currentColor calc(var(--corner-radius) * var(--corner-softness)));
}

.top-left-corner {
  @extend .active-window-corner;
  @include active-corner(left, top, 100% 100%);
}

.top-right-corner {
  @extend .active-window-corner;
  @include active-corner(right, top, 0 100%);
}

.bottom-left-corner {
  @extend .active-window-corner;
  @include active-corner(left, bottom, 100% 0);
}

.bottom-right-corner {
  @extend .active-window-corner;
  @include active-corner(right, bottom, 0 0);
}

.top-margin {
  position: fixed;
  z-index: -2;
  top: 0;
  left: 0;
  right: 0;

 .night & {
    background-color: rgba(var(--accent-rgb), 0.15);
  }

  background-color: rgba(var(--accent-rgb), 0.15);

  .noAnimation & {
    background-color: unset;
    border-bottom: 1px dashed rgba(var(--accent-rgb), 0.5);
    font-smooth: never;
  }
  .night.noAnimation & {
    border-bottom: 1px dashed rgba(var(--accent-rgb), 0.5);
  }
}

a {
  color: blue;

  .night & {
    color: #7b7bff;
  }

  // Links can carry their own colors, including clicked references and rendered HTML.
  .pureMonochrome & {
    color: black !important;
  }
  .pureMonochrome.night & {
    color: white !important;
  }
}

// The marker and its note badge are inline-block on purpose. As plain inline boxes holding only an
// SVG icon (no text), WebKit (iOS WKWebView) leaves their own line-height out of `vertical-align: top`
// and lifts the icon to the line box top, about 0.8em above where Blink (Android WebView) draws it.
// An inline-block's height is its line-height in both engines, so both place the icon alike; Blink's
// icon position does not change. A marker with a "×N" count was already equal: text makes WebKit count it.
.bookmark-marker {
  @extend .superscript;
  display: inline-block;
  font-size: 60%;
  top: -0.8em;
  cursor: pointer;
  > .bookmark-marker-note {
    @extend .superscript;
    display: inline-block;
    font-size: 60%;
    top: -0.5em;
    padding-left: 2px;
  }
}

.ai-doc-marker {
  padding-left: 2px;
}

.divider {
  height: 1em;
}

// The empty space below the text must not be the browser's scroll anchor. Anchored to it, a view below the text moves
// down with every chapter added above it: it stays blank and the next chapter is loaded again and again (#4445).
#bottom {
  padding-bottom: 200vh;
  overflow-anchor: none;
}

.modal-action-button {
  font-size: 120%;
  line-height: 0.5em; // make sure this does not increase modal title height
  &.toggled {
    color: var(--ab-on-primary-container, #d5d5d5);
    .monochrome & {
      color: inherit;
    }
  }

  &.right {
    align-self: flex-end;
  }
  cursor: pointer;
  background-color: inherit;
  border: none;
  // A/B batch 4b residual fix: this button renders inside .modal-header (ModalDialog's close
  // button, plus the buttons/extra-buttons slots used by several modal components). Batch 4b
  // themed the header's background/foreground pair (day: pale tone-90 container / matching dark
  // on- text; night: dark container / light on- text), but this hardcoded `white` ignored that
  // and stayed unreadable against the pale day-mode header (~1.3:1 contrast). Follow the header's
  // foreground instead — `background-color: inherit` right above already establishes that buttons
  // DO pick up inherited paint here, so `inherit` is the natural fix, not a new themed CSS custom
  // property (see themeColors.spec.js EXPECTED_FALLBACKS, which enumerates every such consumer;
  // this file does not need to join it). Night mode is unaffected in practice: modal-header's
  // night rule resolves its themed foreground token to a #e2e2e2 fallback, effectively the same
  // near-white this hardcoded value used to be.
  color: inherit;
  border-radius: 5pt;
  padding: 5pt 5pt;
  margin: 2pt 2pt;
  text-align: center;
  text-decoration: none;
  display: inline-block;
}

.window-id {
  top: var(--top-offset);
  position: fixed;
  padding: 0.5em;
  color: red;

  [dir=ltr] & {
    right: 0;
  }

  [dir=rtl] & {
    left: 0;
  }

  width: 5em;
  height: 1em;
}

.next-page-button {
  position: fixed;
  right: 0;
  bottom: 0;
  top: 0;
  width: 0;
}

.pagenumber {
  z-index: 5;
  position: fixed;
  right: 2mm;
  margin-bottom: 2mm;
  bottom: 0;
  // The label holds "current/total", so it grows leftwards with the page count
  // instead of the text spilling out of a fixed-width pill.
  min-width: 1cm;
  padding: 0 1mm;
  height: 0.5cm;
  font-size: 70%;
  font-weight: bold;
  color: var(--chip-text, var(--text-color));
  background: rgba(var(--chip-rgb), 0.71);
  .noAnimation & {
    background-color: var(--background-color);
    color: var(--text-color);
    border-width: 1px;
    border-style: solid;
    border-color: var(--text-color);
  }
  border-radius: 0.5cm;
  display: flex;
  align-items: center;
  justify-content: center;
  .pagenumber-text {
    white-space: nowrap;
  }
}

.prev-page-button {
  @extend .next-page-button;
  left: 0;
  right: unset;
}

.invisible-bottom-touch-block {
  position: fixed;
  bottom: 0;
  height: 1cm;
  width: 100%;
  background: transparent;
  z-index: 10;

  // Below the 5 of ModalDialog.
  &.underDialogs {
    z-index: 4;
  }
}

.bottom-touch-block {
  position: fixed;
  bottom: 0;
  width: 100%;
  background: var(--background-color);

  // The transparent native window bar sits over this blocker, above the page's noise layer.
  &::before {
    content: "";
    position: absolute;
    inset: 0;
    background-image: url("~@/assets/noise.svg");
    // Tile from the viewport origin, like the fixed reading-area .background, so there is no seam.
    background-attachment: fixed;
    opacity: var(--noise-opacity);
    pointer-events: none;
  }

  .noAnimation & {
    background: var(--background-color);
    border-color: var(--text-color);
    border-top-style: dashed;
    border-width: 1px;
  }
  z-index: 10;
}

.scroll-helper-line {
  position: fixed;
  left: 0;
  right: 0;
  height: 0;
  z-index: 4;
  pointer-events: none;

  &.helper-line-thin-dotted {
    border-top: 1px dotted var(--text-color);
    opacity: 0.3;
  }

  &.helper-line-thin-solid {
    border-top: 1px solid var(--text-color);
    opacity: 0.3;
  }

  &.helper-line-thick-solid {
    border-top: 2px solid var(--text-color);
    opacity: 0.3;
  }

}

.page-buttons {
  position: fixed;
  z-index: 6;
  display: flex;
  flex-direction: column;
  gap: 4px;

  [dir=ltr] & {
    left: 8px;
  }

  [dir=rtl] & {
    right: 8px;
  }

  .page-button {
    width: 54px;
    height: 54px;
    border-radius: 50%;
    border: 1px solid var(--text-color);
    background: var(--background-color);
    color: var(--text-color);
    opacity: 0.6;
    display: flex;
    align-items: center;
    justify-content: center;
    font-size: 21px;
    cursor: pointer;
    -webkit-tap-highlight-color: transparent;

    &:active {
      opacity: 0.9;
    }

    .monochrome & {
      background: white;
      border-color: black;
      color: black;
      opacity: 1;
    }
  }
}


@each $theme, $ink, $paper in (".pureMonochrome", black, white), (".pureMonochrome.night", white, black) {
  #{$theme} {
    .pagenumber { background: $paper; color: $ink; border: 1px solid $ink; border-color: $ink; }
    .scroll-helper-line { opacity: 1; border-top-color: $ink; }
  }
}

</style>
