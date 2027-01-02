/*
 * Copyright (c) 2021-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 *
 * AndBible is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software Foundation,
 * either version 3 of the License, or (at your option) any later version.
 *
 * AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndBible.
 * If not, see http://www.gnu.org/licenses/.
 */


import {computed, nextTick, reactive, Ref, shallowRef, triggerRef} from "vue";
import {emit, setupEventBusListener} from "@/eventbus";
import {isEqual} from "lodash";
import {Deferred, setupWindowEventListener} from "@/utils";
import {BibleViewDocumentType} from "@/types/documents";
import {TextContentType} from "@/types/client-objects";
import Color from "color";

export type StrongsMode = 0 | 1 | 2
/** Which number a word with an inflected and a dictionary form number shows, e.g. 2258, 1510 or 2258/1510. */
export type StrongsNumbering = "AS_IN_BIBLE" | "DICTIONARY_FORM" | "BOTH"
export const strongsModes: Record<string, StrongsMode> = {hidden: 0, inline: 1, links: 2}

export let errorBox = false;
export const white = -1;
export const black = -16777216;

let developmentMode: boolean = false;
export let testMode: boolean = false;

if (process.env.NODE_ENV === "development") {
    developmentMode = true;
}
if (process.env.NODE_ENV === "test") {
    testMode = true;
}

export type Config = {
    developmentMode: boolean,
    testMode: boolean,

    showAnnotations: boolean,
    showChapterNumbers: boolean,
    showVerseNumbers: boolean,
    strongsMode: StrongsMode,
    showMorphology: boolean,
    showRedLetters: boolean,
    showVersePerLine: boolean,
    showNonCanonical: boolean,
    makeNonCanonicalItalic: boolean,
    showSectionTitles: boolean,
    showStrongsSeparately: boolean,
    showFootNotes: boolean,
    showFootNotesInline: boolean,
    showXrefs: boolean,
    expandXrefs: boolean,
    fontFamily: string,
    fontSize: number,

    disableBookmarking: boolean,

    showBookmarks: boolean,
    showMyNotes: boolean,
    showAiDocMarkers: boolean,
    showOrdinals: boolean,
    bookmarksHideLabels: IdType[],
    bookmarksAssignLabels: IdType[],

    colors: {
        dayBackground: number,
        dayNoise: number,
        dayTextColor: number,
        nightBackground: number,
        nightNoise: number,
        nightTextColor: number,
        dayBackgroundImage: string | null,
        nightBackgroundImage: string | null,
        dayBackgroundImageOpacity: number,
        nightBackgroundImageOpacity: number,
    },

    hyphenation: boolean,
    lineSpacing: number,
    justifyText: boolean,
    marginSize: {
        marginLeft: number,
        marginRight: number,
        maxWidth: number,
    },
    topMargin: number,
    showPageNumber: boolean,
    showReadingProgress: boolean,
    infiniteScroll: boolean,
    nonStrongsWordItalic: boolean,
    showMarkAsReadButton: boolean,
    showTitleScrollButton: boolean,
    showMemorizationIndicators: boolean,
    autoTrackReading: boolean,
    pageScrollAmount: number,
    scrollHelperLines: boolean,
    scrollHelperLineStyle: number,
    showPageButtons: boolean,
}

export type BibleModalButtonId = "BOOKMARK"|"BOOKMARK_NOTES"|"MY_NOTES"|"SHARE"|"COMPARE"|"SPEAK"|"MEMORIZE"|"EXPLORE"|"ADD_MEMORIZATION_TARGET"|"REMOVE_MEMORIZATION_TARGET"|"ADD_PARAGRAPH_BREAK"|"LLM_ACTION"
export type GenericModalButtonId = "BOOKMARK"|"BOOKMARK_NOTES"|"SPEAK"|"ADD_PARAGRAPH_BREAK"|"LLM_ACTION"
export type ModalButtonId = BibleModalButtonId | GenericModalButtonId

export type Feature = "add_paragraph_break" | "bookmark_edit_actions"

export type ThemeColors = {
    primary: string,
    onPrimary: string,
    primaryContainer: string,
    onPrimaryContainer: string,
    secondaryContainer: string,
    onSecondaryContainer: string,
};

const THEME_COLOR_PROPERTIES: [keyof ThemeColors, string][] = [
    ["primary", "--ab-primary"],
    ["onPrimary", "--ab-on-primary"],
    ["primaryContainer", "--ab-primary-container"],
    ["onPrimaryContainer", "--ab-on-primary-container"],
    ["secondaryContainer", "--ab-secondary-container"],
    ["onSecondaryContainer", "--ab-on-secondary-container"],
];

/**
 * Theme channels, published as `--ab-primary-rgb` and `--ab-secondary-container-rgb` alongside the hex roles so that
 * common.scss's `--accent-rgb` token can forward them to any rule that needs a TINTED TRANSLUCENT
 * value — such a rule wraps the token in an `rgba(…)` call with the alpha it already had. See
 * common.scss's token block. `color-mix()` would be the modern way to do this and is unavailable:
 * StartupActivity enforces a Chromium 83 floor and `color-mix()` needs 111.
 */
const ACCENT_CHANNELS_PROPERTY = "--ab-primary-rgb";

function colorChannels(color: string): string | null {
    // Runtime bridge payloads can violate the TS contract; Color(null) means black.
    if (typeof color !== "string") return null;
    try {
        return Color(color).rgb().round().array().join(", ");
    } catch {
        // An unparseable value must leave the property UNSET rather than set to junk: an invalid
        // custom property makes every declaration substituting it invalid at computed-value time,
        // which paints nothing at all instead of falling back to the grey.
        return null;
    }
}

/**
 * Applies the workspace theme (A/B batch 4b) as CSS custom properties on the document root.
 * Removing them — which is what a null payload does — restores today's appearance, because every
 * consumer declares `var(--ab-…, <the previous literal>)`.
 */
export function applyThemeColors(colors: ThemeColors | null): void {
    const style = document.documentElement.style;
    for (const [key, property] of THEME_COLOR_PROPERTIES) {
        if (colors) style.setProperty(property, colors[key]);
        else style.removeProperty(property);
    }
    for (const [key, property] of [["primary", ACCENT_CHANNELS_PROPERTY], ["secondaryContainer", "--ab-secondary-container-rgb"]] as const) {
        const channels = colors && colorChannels(colors[key]);
        if (channels) style.setProperty(property, channels);
        else style.removeProperty(property);
    }
}

/** The CSS classes of the BibleView root element (display modes the stylesheets key on). */
export function bibleViewRootClasses(appSettings: AppSettings): Record<string, boolean> {
    return {
        night: appSettings.nightMode,
        noAnimation: appSettings.disableAnimations,
        monochrome: appSettings.monochromeMode,
        colorEink: appSettings.colorEinkMode,
        pureMonochrome: appSettings.pureMonochromeMode,
        strongHighlights: appSettings.strongHighlights,
    };
}

/** What the installed Bible knowledge graph offers; [available] is false and the lists are empty when there is none. */
export type KnowledgeGraphSettings = {
    available: boolean,
    /** Entity types present in the graph, e.g. person, place. */
    types: string[],
    /** Optional data the graph has, e.g. locations, times. */
    features: string[],
}

/** The kind of tab chosen last in the Strong's document: a knowledge graph page or a dictionary. */
export type StrongsTabKind = "entity" | "dictionary"

export type AppSettings = {
    isBottomWindow: boolean,
    topOffset: number,
    bottomOffset: number,
    imeOpen: boolean,
    nightMode: boolean,
    errorBox: boolean,
    favouriteLabels: IdType[],
    recentLabels: IdType[],
    studyPadCursors: Record<IdType, number>,
    autoAssignLabels: IdType[],
    frequentLabels: IdType[],
    hideCompareDocuments: string[],
    rightToLeft: boolean,
    activeWindow: boolean,
    actionMode: boolean,
    hasActiveIndicator: boolean,
    activeSince: number,
    limitAmbiguousModalSize: boolean,
    windowId: IdType,
    disableBibleModalButtons: BibleModalButtonId[],
    disableGenericModalButtons: GenericModalButtonId[],
    /** Any non-NORMAL display colour mode (BW, COLOR_EINK, MONOCHROME). */
    monochromeMode: boolean,
    /** COLOR_EINK: the pure ink/paper look, but bookmark highlights and underlines keep label colours. */
    colorEinkMode: boolean,
    /** Pure ink/paper look: MONOCHROME and COLOR_EINK (#4069). */
    pureMonochromeMode: boolean,
    einkMode: boolean,
    disableAnimations: boolean,
    disableClickToEdit: boolean,
    fontSizeMultiplier: number,
    enabledExperimentalFeatures: Feature[],
    llmConfigured: boolean,
    notesContentType: TextContentType,
    /** False where the platform cannot speak (no TTS): hides speech-only features such as Listen in Loop. */
    speakSupported: boolean,
    fontModuleNames: string[] | null,
    themeColors: ThemeColors | null,
    /**
     * Stronger selection and bookmark highlights for tutorial video captures (Android `-PvideoLook=true`);
     * false keeps the normal look.
     */
    strongHighlights: boolean,
    strongsNumbering: StrongsNumbering,
    knowledgeGraph: KnowledgeGraphSettings,
    strongsLastTabKind: StrongsTabKind,
}

export type CalculatedConfig = Ref<{
    topOffset: number
    topMargin: number
    marginLeft: number
    marginRight: number
    /** The height of the window without the toolbars. */
    pageHeight: number
}>

export function useConfig(documentType: Ref<BibleViewDocumentType>) {
    // text display settings only here. TODO: rename
    const config: Config = reactive({
        developmentMode,
        testMode,

        showAnnotations: true,
        showChapterNumbers: true,
        showVerseNumbers: true,
        strongsMode: strongsModes.hidden,
        showMorphology: false,
        showRedLetters: false,
        showVersePerLine: false,
        showNonCanonical: true,
        makeNonCanonicalItalic: true,
        showSectionTitles: true,
        showStrongsSeparately: false,
        showFootNotes: true,
        showFootNotesInline: false,
        showXrefs: true,
        expandXrefs: false,
        fontFamily: "sans-serif",
        fontSize: 16,

        disableBookmarking: false,

        showBookmarks: true,
        showMyNotes: true,
        showAiDocMarkers: true,
        showOrdinals: false,
        bookmarksHideLabels: [],
        bookmarksAssignLabels: [],

        colors: {
            dayBackground: white,
            dayNoise: 0,
            dayTextColor: black,
            nightBackground: black,
            nightNoise: 0,
            nightTextColor: white,
            dayBackgroundImage: null,
            nightBackgroundImage: null,
            dayBackgroundImageOpacity: 100,
            nightBackgroundImageOpacity: 100,
        },

        hyphenation: true,
        lineSpacing: 10,
        justifyText: false,
        marginSize: {
            marginLeft: 0,
            marginRight: 0,
            maxWidth: 300,
        },
        topMargin: 0,
        showPageNumber: false,
        showReadingProgress: false,
        infiniteScroll: true,
        nonStrongsWordItalic: false,
        showMarkAsReadButton: true,
        showTitleScrollButton: false,
        showMemorizationIndicators: false,
        autoTrackReading: false,
        pageScrollAmount: 100,
        scrollHelperLines: false,
        scrollHelperLineStyle: 0,
        showPageButtons: false,
    });
    const rtl = new URLSearchParams(window.location.search).get("rtl") === "true";
    const nightMode = new URLSearchParams(window.location.search).get("night") === "true";
    const appSettings: AppSettings = reactive({
        topOffset: 0,
        isBottomWindow: false,
        bottomOffset: 100,
        imeOpen: false,
        nightMode: nightMode,
        errorBox: false,
        favouriteLabels: [],
        recentLabels: [],
        studyPadCursors: {},
        autoAssignLabels: [],
        frequentLabels: [],
        hideCompareDocuments: [],
        rightToLeft: rtl,
        activeWindow: false,
        actionMode: false,
        hasActiveIndicator: false,
        activeSince: 0,
        limitAmbiguousModalSize: false,
        windowId: "",
        disableBibleModalButtons: [],
        disableGenericModalButtons: [],
        monochromeMode: false,
        colorEinkMode: false,
        pureMonochromeMode: false,
        einkMode: false,
        disableAnimations: false,
        disableClickToEdit: false,
        fontSizeMultiplier: 1.0,
        enabledExperimentalFeatures: [],
        llmConfigured: false,
        notesContentType: "HTML",
        speakSupported: true,
        fontModuleNames: null,
        themeColors: null,
        strongHighlights: false,
        strongsNumbering: "AS_IN_BIBLE",
        knowledgeGraph: {available: false, types: [], features: []},
        strongsLastTabKind: "entity",
    });

    function calcMmInPx() {
        const el = document.createElement('div') as HTMLElement;
        el.style.width = "1mm"
        document.body.appendChild(el);
        const pixels = el.offsetWidth;
        document.body.removeChild(el);
        return pixels
    }

    const mmInPx = calcMmInPx();

    const isBible = computed(() => documentType.value === "bible");
    const resizeTrigger = shallowRef();
    setupWindowEventListener("resize", () => triggerRef(resizeTrigger));

    const calculatedConfig = computed(() => {
        resizeTrigger.value;
        let topOffset = appSettings.topOffset;
        let topMargin = 0;
        if (isBible.value) {
            topMargin = config.topMargin * mmInPx;
            topOffset += topMargin;
        }
        const windowWidth = window.innerWidth;
        const maxWidth = config.marginSize.maxWidth * mmInPx;
        const leftPadding = config.marginSize.marginLeft * mmInPx;
        const rightPadding = config.marginSize.marginRight * mmInPx;

        const elementWidth = Math.min(maxWidth, windowWidth - leftPadding - rightPadding);
        const margin = (windowWidth - elementWidth) / 2;

        const marginLeft = margin + (leftPadding - rightPadding)/2;
        const marginRight = margin + (rightPadding - leftPadding)/2;
        const pageHeight = window.innerHeight - topOffset - appSettings.bottomOffset;

        return {topOffset, topMargin, marginLeft, marginRight, pageHeight};
    });

    window.bibleViewDebug.config = config;
    window.bibleViewDebug.appSettings = appSettings;

    setupEventBusListener("set_action_mode", (value: boolean) => {
        appSettings.actionMode = value;
    });

    setupEventBusListener("set_active",
        ({hasActiveIndicator, isActive}: { hasActiveIndicator: boolean, isActive: boolean }) => {
            appSettings.activeWindow = isActive;
            appSettings.hasActiveIndicator = hasActiveIndicator;
            if (isActive) {
                appSettings.activeSince = performance.now();
            }
        }
    );

    function compareConfig(newConfig: Config, checkedKeys: (keyof Config)[]) {
        for (const key of checkedKeys) {
            if (newConfig[key] === undefined) continue;
            if (!isEqual(config[key], newConfig[key])) return true;
        }
        return false;
    }

    function getNeedBookmarkRefresh(newConfig: Config, newAppSettings: AppSettings) {
        // Changes the text of the Strong's links, inside which a bookmark highlight may be drawn
        const {strongsNumbering} = newAppSettings;
        if (strongsNumbering !== undefined && strongsNumbering !== appSettings.strongsNumbering) return true;

        // Anything that changes DOM in a significant way needs bookmark refresh
        const keys: (keyof Config)[] = [
            "showAnnotations", "showChapterNumbers", "showVerseNumbers", "strongsMode", "showMorphology",
            "showRedLetters", "showVersePerLine", "showNonCanonical", "makeNonCanonicalItalic", "showSectionTitles",
            "showStrongsSeparately", "showFootNotes", "showFootNotesInline", "showXrefs", "showBookmarks", "showMyNotes", "showAiDocMarkers", "bookmarksHideLabels",
            "nonStrongsWordItalic",
            "showTitleScrollButton"
        ];
        return compareConfig(newConfig, keys);
    }

    setupEventBusListener("set_config",
        async function setConfig(
            {
                config: newConfig,
                appSettings: newAppSettings,
                initial = false
            }: {
                config: Config,
                appSettings: AppSettings,
                initial: boolean
            }
        ) {
            const defer = new Deferred();
            const isBible = documentType.value === "bible"
            // Any non-initial change may reflow text (a hand-kept key list kept going stale), so the
            // listener measures the reading position before the change and restores it only if it moved.
            const needsRefreshLocation = !initial && (isBible || documentType.value === "osis");
            const needBookmarkRefresh = getNeedBookmarkRefresh(newConfig, newAppSettings);

            if (needsRefreshLocation) emit("config_changed", defer)

            if (isBible && needBookmarkRefresh) {
                config.disableBookmarking = true;
                await nextTick();
            }

            // This is just too generic for typescript,
            // but let's take a little exceptional freedoms here in order to keep this simple
            // - thus @ts-ignores...
            for (const i in newConfig) {
                // @ts-ignore
                if (config[i] !== undefined) {
                    // @ts-ignore
                    config[i] = newConfig[i];
                } else if (!i.startsWith("deprecated")) {
                    // @ts-ignore
                    console.error("Unknown setting", i, newConfig[i]);
                }
            }
            config.showChapterNumbers = config.showVerseNumbers;
            for (const j in newAppSettings) {
                // @ts-ignore
                if (appSettings[j] !== undefined) {
                    // @ts-ignore
                    appSettings[j] = newAppSettings[j];
                } else if (!j.startsWith("deprecated")) {
                    // @ts-ignore
                    console.error("Unknown setting", j, appSettings[j]);
                }
            }
            if ("themeColors" in newAppSettings) applyThemeColors(newAppSettings.themeColors ?? null);

            errorBox = appSettings.errorBox;
            if (isBible && needBookmarkRefresh) {
                config.disableBookmarking = false
            }

            if (needsRefreshLocation) {
                await nextTick();
                defer.resolve()
            }
        })

    return {config, appSettings, calculatedConfig};
}
