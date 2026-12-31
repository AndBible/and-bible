/*
 * Copyright (c) 2020-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

import {computed, onMounted, onUnmounted, reactive, Ref, ref, watch} from "vue";
import {sortBy, uniqWith} from "lodash";
import {
    addEventFunction,
    arrayEq,
    EventPriorities,
    findNodeAtOffsetWithNullOffset,
    intersection,
    rangesOverlap
} from "@/utils";
import {setupEventBusListener} from "@/eventbus";
import {useStrings} from "@/composables/strings";
import {highlightRange} from "@/lib/highlight-range";
import {Icon} from "@fortawesome/fontawesome-svg-core";
import {AppSettings, Config, testMode} from "@/composables/config";
import {
    AiDocMarker,
    BaseBookmark,
    BibleBookmark,
    BookmarkDisplayStyle,
    BookmarkOrdinalKey,
    CombinedRange,
    GenericBookmark,
    getBookmarkOrdinalKey,
    Label,
    LabelAndStyle,
    OffsetRange,
    OrdinalAndOffsetRange,
    OrdinalOffset,
    OrdinalRange,
    TextContentType,
} from "@/types/client-objects";
import {ColorParam, Nullable} from "@/types/common";
import Color, {type ColorInstance} from "color";
import {bookmarkIcon, customIconMap, editIcon, speakIcon} from "@/composables/fontawesome";
import {EditActionMode} from "@/types/client-objects";

type LabelId = IdType
type LabelCountMap = Map<LabelId, number>

type StyleRange = {
    highlightedBookmarkIds: Set<IdType>,
    ordinalAndOffsetRange: CombinedRange,
    highlightLabelCount: LabelCountMap,
    underlineLabelCount: LabelCountMap,
    hiddenLabelCount: LabelCountMap,
    highlightLabelIds: IdType[],
    underlineLabelIds: IdType[],
    hiddenLabelIds: IdType[],
    bookmarks: IdType[],
}

/**
 * MONOCHROME (pure black-and-white e-ink) draws a highlight-style label as bold text instead of a
 * background band (#4069). COLOR_EINK shares the pure ink base (`pureMonochromeMode`) but keeps the
 * coloured band, so it is excluded here.
 */
export function highlightsAsBold(appSettings: AppSettings): boolean {
    return appSettings.pureMonochromeMode && !appSettings.colorEinkMode;
}

type LabelAndId = { id: IdType, label: LabelAndStyle }

export function resolveIcon(bookmark: BaseBookmark, label: LabelAndStyle): Icon | null {
    if (bookmark.customIcon != null) {
        const custom = customIconMap.get(bookmark.customIcon);
        if (custom) return custom;
    }
    if (label.customIcon != null) {
        const custom = customIconMap.get(label.customIcon);
        if (custom) return custom;
    }
    return null;
}

// Whole-page bookmarks have ordinalRange as [null, null]
export function isWholePageBookmark(b: BaseBookmark): boolean {
    if (b.ordinalRange === null) return true;
    return b.ordinalRange[0] === null && b.ordinalRange[1] === null;
}

const allStyleRangeArrays = reactive<Set<Ref<StyleRange[]>>>(new Set());
const allStyleRanges = computed(() => {
    const allStyles = [];
    for (const a of allStyleRangeArrays) {
        allStyles.push(...a.value);
    }
    return allStyles;
});

export function isBibleBookmark(bookmark: BaseBookmark): bookmark is BibleBookmark {
    return bookmark.type === "bookmark"
}

export function isGenericBookmark(bookmark: BaseBookmark): bookmark is GenericBookmark {
    return bookmark.type === "generic-bookmark"
}

export function isAiDocMarker(bookmark: BaseBookmark): bookmark is AiDocMarker {
    return bookmark.type === "ai-doc-marker"
}

/** Check if a bookmark/marker is a whole-page item (bookmark or AI doc marker) for a specific page */
export function isWholePageItem(b: BaseBookmark, bookInitials: string, bookKey: string): boolean {
    if (isAiDocMarker(b)) {
        return b.sourceBookInitials === bookInitials && b.sourceBookKey === bookKey;
    }
    return isGenericBookmark(b) && b.bookInitials === bookInitials && b.key === bookKey && isWholePageBookmark(b);
}

export function verseHighlighting(
    {
        highlightLabels,
        highlightLabelCount,
        underlineLabels,
        underlineLabelCount,
        highlightColorFn,
        appSettings,
    }: {
        highlightLabels: LabelAndId[],
        highlightLabelCount: LabelCountMap,
        underlineLabels: LabelAndId[],
        underlineLabelCount: LabelCountMap,
        highlightColorFn: (label: LabelAndStyle, count: number) => ColorInstance,
        appSettings: AppSettings,
    }): string
{
    // Percentage heights allocated to background highlight
    const bgHighlightPercentage = 64;
    const bgHighlightTopMargin = 4;
    const underlineHeight = 4;
    const spaceBetweenLines = 2;
    let gradientCSS = '';

    const monochromeUnderlineColor = Color(appSettings.nightMode ? "white": "black");

    {
        // Generate background gradients
        const highlightColors = [];
        let span = 0;
        for (const {label: s, id} of highlightsAsBold(appSettings) ? [] : highlightLabels) {
            highlightColors.push(highlightColorFn(s, highlightLabelCount.get(id)!).hsl().string());
        }
        if (highlightColors.length !== 0) {
            span = (bgHighlightPercentage - bgHighlightTopMargin) / highlightColors.length;
            gradientCSS += `transparent 0% ${bgHighlightTopMargin}%, `;
            gradientCSS += highlightColors.map((v, idx) => {
                const percent = `${span * idx + bgHighlightTopMargin}% ${span * (idx + 1) + bgHighlightTopMargin}%`
                return `${v} ${percent}`;
            }).join(", ");
        }
    }
    {
        // Generate underline gradients
        const underlineColors = [];
        let span = 0;
        for (const {label: s, id} of underlineLabels) {
            for (let i = 0; i < underlineLabelCount.get(id)!; i++) {
                const color = (appSettings.monochromeMode && !appSettings.colorEinkMode)
                    ? monochromeUnderlineColor
                    : new Color(s.color).hsl();
                underlineColors.push(color.string());
            }
        }
        if (underlineColors.length !== 0) {
            span = (100 - bgHighlightPercentage) / underlineColors.length;
            if (span > underlineHeight) {
                span = underlineHeight
            }
            let gradientPosition = bgHighlightPercentage;
            if (gradientCSS !== '') {
                gradientCSS += ','
            }
            gradientCSS += underlineColors.map(v => {
                const spacingGradient = `transparent ${gradientPosition}% ${gradientPosition + spaceBetweenLines}%`;
                gradientPosition += spaceBetweenLines
                const lineGradient = `${gradientPosition}% ${gradientPosition + span}%`
                gradientPosition += span;
                return `${spacingGradient}, ${v} ${lineGradient}`;
            }).join(", ")
        }
    }
    if (gradientCSS === "") return "";
    gradientCSS += `,transparent 0%`; // Fills the remainder of the background with a transparent color
    return `linear-gradient(to bottom, ${gradientCSS})`;
}

export function bookmarkHighlightColor(label: LabelAndStyle, count: number, appSettings: AppSettings): ColorInstance {
    if (highlightsAsBold(appSettings)) return Color.rgb(0, 0, 0).alpha(0);
    if (appSettings.monochromeMode && !appSettings.colorEinkMode) {
        return appSettings.nightMode ? Color.rgb(180, 180, 180) : Color.rgb(210, 210, 210);
    }
    let c = new Color(label.color);
    // Strong highlights (video look): the pale default alphas barely show on a video frame.
    c = appSettings.strongHighlights
        ? c.alpha(appSettings.nightMode ? 0.5 : 0.55)
        : c.alpha(appSettings.nightMode ? 0.4 : 0.3);
    for (let i = 0; i < count - 1; i++) {
        c = c.opaquer(0.3).darken(0.2);
    }
    return c;
}

// Fixed pseudo-label ID for AI doc markers (matches AI_DOC_LABEL_ID in BookmarkEntities.kt)
const AI_DOC_LABEL_ID = "00000000-0000-ab1e-0000-a1d0c00001a1";

/** AI doc marker color (blue-ish), same as __AI_LABEL__ in BookmarkEntities.kt */
export const AI_DOC_COLOR = 0xFF6464FF;

const AI_DOC_LABEL_STYLE: LabelAndStyle = {
    id: AI_DOC_LABEL_ID,
    // Getter: the translated name is only known once the language file has loaded.
    get name() { return useStrings().aiDocumentsName },
    isRealLabel: false,
    style: {
        color: AI_DOC_COLOR,
        isSpeak: false,
        isParagraphBreak: false,
        displayStyle: "MARKER",
        displayStyleWholeVerse: "MARKER",
        customIcon: "robot",
    },
    // Flatten style fields into LabelAndStyle (Label & BookmarkStyle)
    color: AI_DOC_COLOR,
    isSpeak: false,
    isParagraphBreak: false,
    displayStyle: "MARKER",
    displayStyleWholeVerse: "MARKER",
    customIcon: "robot",
};

export function useGlobalBookmarks(config: Config) {
    const bookmarkLabels = reactive<Map<IdType, LabelAndStyle>>(new Map());
    const bookmarks = reactive<Map<IdType, BaseBookmark>>(new Map());
    const bookmarkIdsByOrdinal: Map<BookmarkOrdinalKey, Set<IdType>> = reactive(new Map());

    // Ensure AI doc pseudo-label is always available for marker rendering
    bookmarkLabels.set(AI_DOC_LABEL_ID, AI_DOC_LABEL_STYLE);

    function addBookmarkToOrdinalMap(b: BaseBookmark) {
        if (!b.ordinalRange) return;
        for (let o = b.ordinalRange[0]; o <= b.ordinalRange[1]; o++) {
            const key = getBookmarkOrdinalKey(b, o);
            let bSet: Set<IdType> | undefined = bookmarkIdsByOrdinal.get(key);
            if (!bSet) {
                bSet = reactive<Set<IdType>>(new Set());
                bookmarkIdsByOrdinal.set(key, bSet);
            }
            bSet.add(b.id);
        }
    }

    function removeBookmarkFromOrdinalMap(b: BaseBookmark) {
        if (!b.ordinalRange) return;
        for (let o = b.ordinalRange[0]; o <= b.ordinalRange[1]; o++) {
            const bSet = bookmarkIdsByOrdinal.get(getBookmarkOrdinalKey(b, o))
            if (bSet) {
                bSet.delete(b.id);
            }
        }
    }

    let count = 1;

    const labelsUpdated = ref<number>(0);

    function updateBookmarkLabels(inputData: Label[]) {
        if (!inputData.length) return
        for (const v of inputData) {
            bookmarkLabels.set(v.id || `new-id-(${count++})`, {...v, ...v.style})
        }
        labelsUpdated.value++;
    }

    function deleteBookmarkLabels(inputData: IdType[], unlabeledLabelId: IdType) {
        if (!inputData.length) return
        const deleted = new Set(inputData);
        // Match the database's cascades on the bookmarks this view already has. Don't replace
        // their verse text/OSIS or re-index ordinals for a label-only change.
        for (const [id, bookmark] of bookmarks) {
            if (isAiDocMarker(bookmark)) continue;
            const lostPrimary = bookmark.primaryLabelId !== null && deleted.has(bookmark.primaryLabelId);
            if (!lostPrimary && !bookmark.labels.some(labelId => deleted.has(labelId))) continue;
            const labels = bookmark.labels.filter(labelId => !deleted.has(labelId));
            bookmarks.set(id, {
                ...bookmark,
                labels: labels.length ? labels : [unlabeledLabelId],
                primaryLabelId: lostPrimary ? null : bookmark.primaryLabelId,
                bookmarkToLabels: bookmark.bookmarkToLabels.filter(link => !deleted.has(link.labelId)),
            });
        }
        for (const v of inputData) {
            bookmarkLabels.delete(v)
        }
        labelsUpdated.value++;
    }

    function updateBookmarks(inputData: BaseBookmark[]) {
        for (const v of inputData) {
            const bmark = {...v, hasNote: !!v.notes};
            bookmarks.set(v.id, bmark);
            addBookmarkToOrdinalMap(bmark);
        }
    }

    function clearBookmarks() {
        bookmarks.clear();
        bookmarkIdsByOrdinal.clear();
    }

    setupEventBusListener("remove_ranges", function removeRanges() {
        window.getSelection()!.removeAllRanges();
    })

    setupEventBusListener("delete_bookmarks", function deleteBookmarks(bookmarkIds: IdType[]) {
        for (const bId of bookmarkIds) {
            const bookmark = bookmarks.get(bId);
            if (!bookmark) continue;
            removeBookmarkFromOrdinalMap(bookmark);
            bookmarks.delete(bId)
        }
    });

    setupEventBusListener("add_or_update_bookmarks", function addOrUpdateBookmarks(bookmarks: BaseBookmark[]) {
        updateBookmarks(bookmarks)
    });

    setupEventBusListener("bookmark_note_modified",
        ({id, notes, notesContentType, lastUpdatedOn}: {
            id: IdType, notes: Nullable<string>, notesContentType: Nullable<TextContentType>, lastUpdatedOn: number
        }) => {
            const b = bookmarks.get(id);
            if (b) {
                b.notes = notes;
                b.notesContentType = notesContentType;
                b.hasNote = !!notes;
                b.lastUpdatedOn = lastUpdatedOn
            }
        });

    setupEventBusListener("update_labels", function updateLabels(labels: Label[]) {
        return updateBookmarkLabels(labels);
    })

    setupEventBusListener("delete_labels", deleteBookmarkLabels);

    setupEventBusListener("add_or_update_ai_doc_markers", function onAiDocMarkers(markers: AiDocMarker[]) {
        updateBookmarks(markers);
    })

    setupEventBusListener("delete_ai_doc_markers", function onDeleteAiDocMarkers(ids: IdType[]) {
        for (const id of ids) {
            const bookmark = bookmarks.get(id);
            if (bookmark) {
                removeBookmarkFromOrdinalMap(bookmark);
                bookmarks.delete(id);
            }
        }
    })

    window.bibleViewDebug.bookmarks = bookmarks;
    window.bibleViewDebug.allStyleRanges = allStyleRanges;
    window.bibleViewDebug.bookmarkLabels = bookmarkLabels;

    return {
        bookmarkLabels,
        bookmarkMap: bookmarks,
        bookmarks: computed(() => {
            if (config.disableBookmarking) return [];
            return Array.from(bookmarks.values());
        }),
        labelsUpdated,
        updateBookmarkLabels,
        updateBookmarks,
        allStyleRanges,
        clearBookmarks,
        bookmarkIdsByOrdinal,
    }
}

export function useBookmarks(
    documentId: string,
    ordinalRange: OrdinalRange,
    {bookmarks, bookmarkMap, bookmarkLabels, labelsUpdated}: {
        bookmarks: Ref<BaseBookmark[]>,
        bookmarkMap: Map<IdType, BaseBookmark>,
        bookmarkLabels: Map<IdType, LabelAndStyle>,
        labelsUpdated: Ref<number>,
    },
    bookInitials: string,
    key: string|null,
    isBibleDocument: boolean,
    documentReady: Ref<boolean>,
    {adjustedColor}: { adjustedColor: (color: ColorParam) => ColorInstance },
    config: Config,
    appSettings: AppSettings)
{
    const isMounted = ref(0);

    onMounted(() => isMounted.value++);
    onUnmounted(() => isMounted.value--);

    const noOrdinalNeeded = (b: BaseBookmark) => isWholePageBookmark(b) && ordinalRange === null
    const checkOrdinal = (b: BaseBookmark) => {
        return !isWholePageBookmark(b) && ordinalRange !== null
            && rangesOverlap(b.ordinalRange!, ordinalRange, {addRange: true, inclusive: true})
    };

    const checkOrdinalEnd = (b: BaseBookmark) => {
        if (isWholePageBookmark(b) || ordinalRange == null) return false
        const bOrdinalRange: OrdinalRange = [b.ordinalRange![1], b.ordinalRange![1]]
        return rangesOverlap(bOrdinalRange, ordinalRange, {addRange: true, inclusive: true})
    };

    function getBookmarkStyleLabel(bookmark: BaseBookmark) {
        return bookmarkLabels.get(bookmark.primaryLabelId || bookmark.labels[0])!;
    }

    function hasSpeakLabel(bookmark: BaseBookmark) {
        return bookmark.labels.some(l => bookmarkLabels.get(l)!.isSpeak);
    }

    const documentBookmarks = computed(() => {
        if (!documentReady.value) return [];
        return bookmarks.value.filter(b => {
            if (isAiDocMarker(b)) {
                if (isBibleDocument) return checkOrdinal(b);
                return isWholePageItem(b, bookInitials, key!);
            } else if(isBibleDocument) {
                return isBibleBookmark(b) && (noOrdinalNeeded(b) || checkOrdinal(b));
            } else {
                return isGenericBookmark(b) && bookInitials === b.bookInitials && key == b.key;
            }
        })
    });

    function truncateToOrdinalRange(bookmark: BaseBookmark): OrdinalAndOffsetRange {
        const b: { ordinalRange: OrdinalRange | null; offsetRange: OffsetRange | null } = {
            ordinalRange: bookmark.ordinalRange ? [...bookmark.ordinalRange] as OrdinalRange : null,
            offsetRange: bookmark.offsetRange ? [...bookmark.offsetRange] as OffsetRange : null,
        };
        b.offsetRange = b.offsetRange || [0, null]
        if (!b.ordinalRange) {
            b.ordinalRange = ordinalRange ? ordinalRange.slice() as OrdinalRange : [0, 0];
        }
        if (ordinalRange && b.ordinalRange[0] < ordinalRange[0]) {
            b.ordinalRange[0] = ordinalRange[0];
            b.offsetRange[0] = 0;
        }
        if (ordinalRange && b.ordinalRange[1] > ordinalRange[1]) {
            b.ordinalRange[1] = ordinalRange[1];
            b.offsetRange[1] = null;
        }
        return b as OrdinalAndOffsetRange;
    }

    function combinedRange(b: BaseBookmark): CombinedRange {
        const r = truncateToOrdinalRange(b);
        if (b.bookInitials !== bookInitials) {
            r.offsetRange[0] = 0;
            r.offsetRange[1] = null;
        }
        return [[r.ordinalRange[0], r.offsetRange[0]], [r.ordinalRange[1], r.offsetRange[1]]]
    }

    function removeZeroLengthRanges(splitPoints: OrdinalOffset[]) {
        const arr2 = [];
        for (let i = 0; i < splitPoints.length - 1; i++) {
            const [[ord1, off1], [ord2, off2]] = [splitPoints[i], splitPoints[i + 1]];

            if (!(ord2 === ord1 + 1 && off2 === 0 && off1 === null)) {
                arr2.push(splitPoints[i]);
            }
        }
        if (splitPoints.length > 0) {
            arr2.push(splitPoints[splitPoints.length - 1]);
        }
        return arr2;
    }

    /*
     Arbitrary (not verse-boundary-starting/ending) ranges that span multiple verses need to be split
     For example [1,1 - 2,end] => [1,1 - 1,end],[2,0 - 2,end], such that second range can be optimized
     when rendering highlight.
    */
    function splitMore(splitPoints: OrdinalOffset[]): OrdinalOffset[] {
        const arr2: OrdinalOffset[] = [];
        for (let i = 0; i < splitPoints.length - 1; i++) {
            const [[startOrd, startOff], [endOrd, endOff]] = [splitPoints[i], splitPoints[i + 1]];
            arr2.push([startOrd, startOff])

            if (startOrd !== endOrd) {
                if (startOff) arr2.push([startOrd + 1, 0]);
                if (endOff && (!startOff || endOrd > startOrd + 1)) arr2.push([endOrd - 1, null]);
            }
        }

        if (splitPoints.length > 0) {
            arr2.push(splitPoints[splitPoints.length - 1]);
        }
        return arr2;
    }

    function sortedUniqueSplitPoints(splitPoints: OrdinalOffset[]) {
        let sps = sortBy(splitPoints, [v => v[0], v => {
            const val = v[1];
            if (val === null) return Number.MAX_VALUE;
            else return val;
        }
        ])
        sps = uniqWith(sps, (v1, v2) => v1[0] === v2[0] && v1[1] === v2[1]);
        sps = removeZeroLengthRanges(sps);
        sps = splitMore(sps);
        return sps;
    }

    function startPoint(point: OrdinalOffset): OrdinalOffset {
        if (point[1] === null) {
            return [point[0] + 1, 0];
        } else
            return point;
    }

    function endPoint(point: OrdinalOffset): OrdinalOffset {
        if (point[1] === 0) {
            return [point[0] - 1, null];
        } else
            return point;
    }

    /** The one style that is actually drawn for this bookmark: the label's axis for its kind. */
    function styleFor(b: BaseBookmark, label: LabelAndStyle): BookmarkDisplayStyle {
        return b.wholeVerse ? label.displayStyleWholeVerse : label.displayStyle;
    }

    function showHighlight(b: BaseBookmark) {
        if (isWholePageBookmark(b)) return false;
        return b.offsetRange == null || b.bookInitials === bookInitials;
    }

    const highlightBookmarks = computed<BaseBookmark[]>(() => documentBookmarks.value.filter(b => !isAiDocMarker(b) && showHighlight(b)))

    const markerBookmarks = computed(
        () => {
            isMounted.value;
            return documentBookmarks.value
                .filter(b => {
                    if (isAiDocMarker(b)) return config.showAiDocMarkers && checkOrdinalEnd(b);
                    if (!checkOrdinalEnd(b)) return false;
                    return !showHighlight(b) &&
                        ((b.hasNote && config.showMyNotes) || config.showBookmarks);
                })
        }
    )

    const styleRanges = computed<StyleRange[]>(function styleRanges(): StyleRange[] {
        isMounted.value;
        if (!testMode && !isMounted.value) return [];
        labelsUpdated.value;

        let splitPoints: OrdinalOffset[] = [];

        for (const b of highlightBookmarks.value.map(v => {
            v.hasNote; // make hasNote a dependency for this styleRanges computed property
            return combinedRange(v)
        })) {
            splitPoints.push(b[0])
            splitPoints.push(b[1])
        }

        splitPoints = sortedUniqueSplitPoints(splitPoints)

        const styleRanges: StyleRange[] = [];
        const hideLabels = new Set(config.bookmarksHideLabels);

        for (let i = 0; i < splitPoints.length - 1; i++) {
            const ordinalAndOffsetRange: CombinedRange = [startPoint(splitPoints[i]), endPoint(splitPoints[i + 1])];
            const highlightLabels: Set<IdType> = new Set();
            const underlineLabels: Set<IdType> = new Set();

            const highlightLabelCount: LabelCountMap = new Map();
            const underlineLabelCount: LabelCountMap = new Map();

            const hiddenLabels: Set<IdType> = new Set();
            const hiddenLabelCount: LabelCountMap = new Map();
            const highlightedBookmarkIds: Set<IdType> = new Set();

            const filteredBookmarks = highlightBookmarks.value
                .filter(b => rangesOverlap(combinedRange(b), ordinalAndOffsetRange));

            filteredBookmarks.forEach(b => {
                const label = getBookmarkStyleLabel(b);
                const labelId = label.id;
                const style = styleFor(b, label);
                const forcedHidden = hideLabels.size > 0 && intersection(new Set(b.labels), hideLabels).size > 0;

                // MARKER shares the hidden bucket on purpose: a marker draws an icon (see the icon
                // pass below) and no text decoration at all.
                if (forcedHidden || style === "HIDDEN" || style === "MARKER") {
                    hiddenLabels.add(labelId);
                    hiddenLabelCount.set(labelId, (hiddenLabelCount.get(labelId) || 0) + 1);
                } else if (style === "UNDERLINE") {
                    underlineLabels.add(labelId);
                    underlineLabelCount.set(labelId, (underlineLabelCount.get(labelId) || 0) + 1);
                    highlightedBookmarkIds.add(b.id);
                } else {
                    highlightLabels.add(labelId);
                    highlightLabelCount.set(labelId, (highlightLabelCount.get(labelId) || 0) + 1);
                    highlightedBookmarkIds.add(b.id);
                }
            });

            const containedBookmarks = filteredBookmarks.map(b => b.id);

            if (highlightLabels.size > 0 || underlineLabels.size > 0 || hiddenLabels.size > 0) {
                styleRanges.push({
                    highlightedBookmarkIds,
                    ordinalAndOffsetRange,
                    highlightLabelCount,
                    underlineLabelCount,
                    hiddenLabelCount,
                    highlightLabelIds: Array.from(highlightLabels),
                    underlineLabelIds: Array.from(underlineLabels),
                    hiddenLabelIds: Array.from(hiddenLabels),
                    bookmarks: containedBookmarks,
                });
            }
        }
        return styleRanges;
    })

    function styleForStyleRange(styleRange: StyleRange) {
        const {highlightLabelIds, underlineLabelIds, highlightLabelCount, underlineLabelCount} = styleRange;
        const highlightLabels = Array.from(highlightLabelIds)
            .map(v => ({
                id: v,
                label: bookmarkLabels.get(v)!
            })).filter(l => !l.label.isSpeak);
        const underlineLabels = Array.from(underlineLabelIds)
            .map(v => ({
                id: v,
                label: bookmarkLabels.get(v)!
            })).filter(l => !l.label.isSpeak);

        return verseHighlighting({
            highlightLabels,
            highlightLabelCount,
            underlineLabels,
            underlineLabelCount,
            highlightColorFn: highlightColor,
            appSettings
        });
    }

    function highlightColor(label: LabelAndStyle, count: number): ColorInstance {
        return bookmarkHighlightColor(label, count, appSettings);
    }

    const undoHighlights: (() => void)[] = [];
    const undoMarkers: (() => void)[] = [];

    function getIconElement(faIcon: Icon, iconColor: string, hasNote: boolean) {
        const container = document.createElement("span")
        container.appendChild(faIcon.node[0])
        container.style.color = iconColor;
        if (hasNote) {
            const editContainer = document.createElement("span")
            editContainer.classList.add("bookmark-marker-note");
            editContainer.appendChild(editIcon.node[0]);
            container.appendChild(editContainer);
        }
        container.classList.add("bookmark-marker");
        container.classList.add("skip-offset");
        return container;
    }

    function parseEditActionContent(content: string): DocumentFragment {
        const fragment = document.createDocumentFragment();
        
        // Split content by XML tags while preserving the tags
        const parts = content.split(/(<br\s*\/?>|<subtitle>.*?<\/subtitle>)/);
        
        for (const part of parts) {
            if (!part) continue;
            
            if (part.match(/^<br\s*\/?>$/)) {
                // Paragraph break
                const spanElement = document.createElement("span");
                spanElement.className = "paragraphBreak skip-offset";
                fragment.appendChild(spanElement);
            } else if (part.match(/^<subtitle>(.*?)<\/subtitle>$/)) {
                // Subtitle
                const match = part.match(/^<subtitle>(.*?)<\/subtitle>$/);
                if (match) {
                    const h3Element = document.createElement("h3");
                    h3Element.className = "titleStyle skip-offset";
                    h3Element.textContent = match[1];
                    fragment.appendChild(h3Element);
                }
            } else {
                // Regular text
                if (part.trim()) {
                    const textNode = document.createTextNode(part);
                    fragment.appendChild(textNode);
                }
            }
        }
        
        return fragment;
    }

    function createEditActionElement(bookmark: BaseBookmark): HTMLElement | null {
        const editAction = bookmark.editAction;
        // Older bookmarks can have an insertion mode saved without any content.
        if (!editAction.mode || !editAction.content?.trim()) return null;

        const container = document.createElement("span");
        container.classList.add("bookmark-edit-action", "skip-offset");
        
        const content = parseEditActionContent(editAction.content);
        container.appendChild(content);
        
        return container;
    }

    function highlightStyleRange(styleRange: StyleRange) {
        const [[startOrdinal, startOff], [endOrdinal, endOff]] = styleRange.ordinalAndOffsetRange;
        let firstElement: Element | null = null, lastElement: Element | null = null;
        const style = config.showBookmarks ? styleForStyleRange(styleRange) : "";
        const bookmarks = styleRange.bookmarks.map(bId => bookmarkMap.get(bId)!);
        // Only a class: the text nodes stay as they are, so ordinal offsets are unaffected.
        function boldElement(elem: Element) {
            if (!config.showBookmarks || !highlightsAsBold(appSettings) ||
                !styleRange.highlightLabelIds.some(id => !bookmarkLabels.get(id)!.isSpeak)) return;
            elem.classList.add("mono-bold");
            undoHighlights.push(() => elem.classList.remove("mono-bold"));
        }

        function addBookmarkEventFunctions(event: MouseEvent) {
            for (const b of bookmarks) {
                const hidden = !styleRange.highlightedBookmarkIds.has(b.id);
                const priority = hidden ? EventPriorities.HIDDEN_BOOKMARK : EventPriorities.VISIBLE_BOOKMARK;
                addEventFunction(event, null, {bookmarkId: b.id, priority, hidden});
            }
        }

        // Handle whole verse spanning styling
        if (!startOff && !endOff) {
            const lastOrdinal = (endOff === null ? endOrdinal : endOrdinal - 1)
            for (let ord = startOrdinal; ord <= lastOrdinal; ord++) {
                const elem = document.querySelector(`#doc-${documentId} #o-${ord}`) as HTMLElement;
                if (elem == null) {
                    console.error("Element is not found!", documentId, ord);
                    continue;
                }
                firstElement ??= elem;
                lastElement = elem;
                const oldStyle = elem.style.backgroundImage;
                elem.classList.add("bookmarked")
                elem.style.backgroundImage = style;
                boldElement(elem);
                elem.addEventListener("click", addBookmarkEventFunctions)
                undoHighlights.push(() => {
                    elem.style.backgroundImage = oldStyle;
                    elem.classList.remove("bookmarked")
                    elem.removeEventListener("click", addBookmarkEventFunctions)
                });

            }
        } else { // Handle styling of ranges that start or end within the verse
            const firstElem = document.querySelector(`#doc-${documentId} #o-${startOrdinal}`);
            const secondElem = document.querySelector(`#doc-${documentId} #o-${endOrdinal}`);
            if (firstElem === null || secondElem === null) {
                console.error("Element is not found!", documentId, startOrdinal, endOrdinal);
                return;
            }
            const first = findNodeAtOffsetWithNullOffset(firstElem, startOff);
            const second = findNodeAtOffsetWithNullOffset(secondElem, endOff);
            if (!(first && second)) {
                console.error("Node not found!", {first, second, firstElem, startOff, secondElem, endOff});
                return;
            }
            const range = new Range();
            range.setStart(first.node, first.offset);
            range.setEnd(second.node, second.offset);
            if (!range.collapsed) {
                const highlightResult = highlightRange(range, 'span', {style: `background-image: ${style};`, class: 'bookmarked'});
                if (highlightResult) {
                    const {undo, highlightElements} = highlightResult;
                    firstElement = highlightElements[0];
                    lastElement = highlightElements[highlightElements.length - 1];
                    highlightElements.forEach(elem => elem.addEventListener("click", (event: MouseEvent) => addBookmarkEventFunctions(event)));
                    highlightElements.forEach(elem => boldElement(elem));
                    undoHighlights.push(undo);
                } else {
                    console.error("Highlight range failed!", {
                        first, second,
                        firstElem, secondElem,
                        startOff, endOff,
                        startOrdinal, endOrdinal,
                        range,
                        style,
                    });
                    firstElement = firstElem;
                    lastElement = secondElem;
                }
            } else {
                firstElement = firstElem;
                lastElement = secondElem;
            }
        }
        // A bookmark (e.g. a note) on verses that this module does not contain (#3515) has
        // nothing to attach its icons to; inserting them would throw and abort highlighting
        // of the remaining style ranges.
        if (firstElement === null || lastElement === null) return;
        // Add speak labels to the beginning of verse
        if (config.showBookmarks) {
            for (const b of bookmarks.filter(b => arrayEq(combinedRange(b)[0], [startOrdinal, startOff]))) {
                if (hasSpeakLabel(b)) {
                    const label = getBookmarkStyleLabel(b);
                    const color = appSettings.pureMonochromeMode ? (appSettings.nightMode ? "white" : "black")
                        : adjustedColor(appSettings.monochromeMode ? "black" : "red").string();
                    const resolvedIcon = resolveIcon(b, label) ?? speakIcon;
                    const iconElement = getIconElement(resolvedIcon, color, false);
                    iconElement.addEventListener("click", event => addEventFunction(event,
                        null, {bookmarkId: b.id, priority: EventPriorities.BOOKMARK_MARKER}));
                    firstElement.parentElement!.insertBefore(iconElement, firstElement);
                    undoHighlights.push(() => iconElement.remove());
                }
            }
        }
        // Add bookmark marker for marker style bookmarks & My Notes symbols & to the end of bookmark
        if (config.showBookmarks || config.showMyNotes) {
            const bookmarkList: BaseBookmark[] = [];
            let hasNote = false;

            for (const b of bookmarks.filter(b => arrayEq(combinedRange(b)[1], [endOrdinal, endOff]))) {
                const bookmarkLabel = getBookmarkStyleLabel(b);
                const style = styleFor(b, bookmarkLabel);
                if (style !== "HIDDEN") {
                    if ((config.showBookmarks && (style === "MARKER" || resolveIcon(b, bookmarkLabel) !== null))
                        || (config.showMyNotes && b.hasNote)) {
                        bookmarkList.push(b)
                        if (b.hasNote) {
                            hasNote = true;
                        }
                    }
                }
            }

            const bookmark = bookmarkList[0];
            if (bookmark) {
                const bookmarkLabel = getBookmarkStyleLabel(bookmark);
                const color = appSettings.pureMonochromeMode ? (appSettings.nightMode ? "white" : "black")
                    : adjustedColor(appSettings.monochromeMode ? "black" : bookmarkLabel.color).string();
                const defaultIcon = hasNote ? editIcon : bookmarkIcon;
                const resolvedIcon = resolveIcon(bookmark, bookmarkLabel);
                const iconElement = getIconElement(resolvedIcon ?? defaultIcon, color, resolvedIcon !== null && hasNote);
                iconElement.addEventListener("click", event => {
                    for (const b of bookmarkList) {
                        addEventFunction(event, null, {bookmarkId: b.id, priority: EventPriorities.BOOKMARK_MARKER});
                    }
                });
                lastElement!.parentNode!.insertBefore(iconElement, lastElement!.nextSibling);
                if (bookmarkList.length > 1) {
                    iconElement.appendChild(document.createTextNode(`×${bookmarkList.length}`));
                }
                undoHighlights.push(() => iconElement.remove());
            }

        }
        
        // Handle edit actions (PREPEND, APPEND)
        if (config.showBookmarks) {
            for (const b of bookmarks) {
                const bookmarkRange = combinedRange(b);
                if (b.editAction.mode === EditActionMode.PREPEND && arrayEq(bookmarkRange[0], [startOrdinal, startOff])) {
                    // PREPEND: Add content before the bookmark start
                    const editElement = createEditActionElement(b);
                    if (editElement) {
                        editElement.addEventListener("click", event => addEventFunction(event,
                            null, {bookmarkId: b.id, priority: EventPriorities.BOOKMARK_MARKER}));
                        firstElement.parentElement!.insertBefore(editElement, firstElement);
                        undoHighlights.push(() => editElement.remove());
                    }
                } else if (b.editAction.mode === EditActionMode.APPEND && arrayEq(bookmarkRange[1], [endOrdinal, endOff])) {
                    // APPEND: Add content after the bookmark end
                    const editElement = createEditActionElement(b);
                    if (editElement) {
                        editElement.addEventListener("click", event => addEventFunction(event,
                            null, {bookmarkId: b.id, priority: EventPriorities.BOOKMARK_MARKER}));
                        lastElement!.parentNode!.insertBefore(editElement, lastElement!.nextSibling);
                        undoHighlights.push(() => editElement.remove());
                    }
                }

                // Handle paragraph breaks by special label
                const bookmarkLabel = getBookmarkStyleLabel(b);
                if (bookmarkLabel.isParagraphBreak) {
                    if (arrayEq(bookmarkRange[1], [endOrdinal, endOff])) {
                        // Add paragraph break after the bookmark end
                        const paragraphBreakElement = document.createElement("span");
                        paragraphBreakElement.className = "paragraphBreak skip-offset";
                        paragraphBreakElement.addEventListener("click", event => addEventFunction(event,
                            null, {bookmarkId: b.id, priority: EventPriorities.BOOKMARK_MARKER}));
                        lastElement!.parentNode!.insertBefore(paragraphBreakElement, lastElement!.nextSibling);
                        undoHighlights.push(() => paragraphBreakElement.remove());
                    }
                }
            }
        }
    }

    function addMarkers() {
        const bookmarkMap = new Map();
        const hideLabels = new Set(config.bookmarksHideLabels);

        for (const b of markerBookmarks.value) {
            if (!b.ordinalRange) continue;
            // Add event listener to all verses within bookmark range
            for (let ordinal = b.ordinalRange[0]; ordinal <= b.ordinalRange[1]; ordinal++) {
                const elem = document.querySelector(`#doc-${documentId} #o-${ordinal}`) as HTMLElement;
                if (!elem) continue;
                const func = (event: MouseEvent) => {
                    addEventFunction(event, null, {
                        bookmarkId: b.id,
                        hidden: true,
                        priority: EventPriorities.HIDDEN_BOOKMARK
                    })
                };
                elem.addEventListener("click", func)
                undoMarkers.push(() => elem.removeEventListener("click", func));
            }

            // Marker is put to the last verse of the range. AI doc markers, like bookmarks,
            // only appear on the page where their range ends (see markerBookmarks/checkOrdinalEnd),
            // so the end ordinal is always present on this page.
            const key = b.ordinalRange[1];
            const bookmarkLabel = getBookmarkStyleLabel(b);
            if (styleFor(b, bookmarkLabel) !== "HIDDEN" && intersection(new Set(b.labels), hideLabels).size === 0) {
                const value = bookmarkMap.get(key) || [];
                value.push(b);
                bookmarkMap.set(key, value);
            }
        }
        for (const [lastOrdinal, bookmarkList] of bookmarkMap) {
            const lastElement = document.querySelector(`#doc-${documentId} #o-${lastOrdinal}`) as HTMLElement | null;
            if (!lastElement) continue; // verse missing from this module (#3515)
            const b = bookmarkList[0];
            const bookmarkLabel = getBookmarkStyleLabel(b);
            const color = appSettings.pureMonochromeMode ? (appSettings.nightMode ? "white" : "black")
                : adjustedColor(appSettings.monochromeMode ? "black" : bookmarkLabel.color).string();
            const defaultIcon = b.hasNote ? editIcon : bookmarkIcon;
            const resolvedIcon = resolveIcon(b, bookmarkLabel);
            const iconElement = getIconElement(resolvedIcon ?? defaultIcon, color, resolvedIcon != null && b.hasNote);
            iconElement.addEventListener("click", event => {
                for (const b of bookmarkList) {
                    addEventFunction(event, null, {bookmarkId: b.id, priority: EventPriorities.BOOKMARK_MARKER});
                }
            });
            if (bookmarkList.length > 1) {
                iconElement.appendChild(document.createTextNode(`×${bookmarkList.length}`));
            }
            lastElement.parentNode!.insertBefore(iconElement, lastElement.nextSibling);
            undoMarkers.push(() => iconElement.remove());
        }
    }

    function removeHighLights() {
        undoHighlights.forEach(v => v())
        undoHighlights.splice(0);
    }

    function removeMarkers() {
        undoMarkers.forEach(v => v())
        undoMarkers.splice(0);
    }

    function addHighLights() {
        for (const s of styleRanges.value) {
            try {
                highlightStyleRange(s);
            } catch (error) {
                console.error("Bookmark highlight range failed", {
                    documentId, bookmarks: s.bookmarks, ordinalAndOffsetRange: s.ordinalAndOffsetRange,
                }, error);
            }
        }
    }

    window.bibleViewDebug.removeHighLights = removeHighLights;
    window.bibleViewDebug.addHighLights = addHighLights;

    watch([styleRanges, () => [config.showBookmarks, appSettings.monochromeMode,
        appSettings.colorEinkMode, appSettings.pureMonochromeMode, appSettings.nightMode]], () => {
        if (!isMounted.value) return;
        removeHighLights();
        addHighLights();
    }, {flush: 'post'});

    watch([markerBookmarks, () => [appSettings.monochromeMode, appSettings.colorEinkMode,
        appSettings.pureMonochromeMode, appSettings.nightMode]], () => {
        if (!isMounted.value) return;
        removeMarkers();
        addMarkers();
    }, {flush: 'post'});

    onMounted(() => {
        allStyleRangeArrays.add(styleRanges);
    })
    onUnmounted(() => {
        allStyleRangeArrays.delete(styleRanges);
    });

    return {styleRanges, markerBookmarks};
}
