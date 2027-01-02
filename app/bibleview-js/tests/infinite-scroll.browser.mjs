import assert from 'node:assert/strict';
import {after, before, test} from 'node:test';
import {chromium} from 'playwright';
import {createServer} from 'vite';

// jsdom has no layout, scroll limits or scroll anchoring. Exercise the real Vue page in Chromium instead (#4445).
// Run: CHROMIUM_PATH=/opt/google/chrome/chrome node --test tests/infinite-scroll.browser.mjs
let server;
let browser;
let origin;
before(async () => {
    server = await createServer({define: {'process.env.NODE_ENV': JSON.stringify('debug')}, server: {port: 0}});
    await server.listen();
    origin = server.resolvedUrls.local[0];
    browser = await chromium.launch({executablePath: process.env.CHROMIUM_PATH, headless: true, args: ['--no-sandbox']});
});
after(async () => {
    await browser?.close();
    await server?.close();
});

/** Opens chapter 5 of a book of [lastChapter] chapters. The stand-in native side answers chapter requests after [delay] ms. */
async function openBook({lastChapter = 30, verses = 40, delay = 60} = {}) {
    const page = await browser.newPage({viewport: {width: 800, height: 600}});
    await page.addInitScript(({lastChapter, verses, delay}) => {
        const chapter = n => ({
            id: `chapter-${n}`, type: 'bible', bookInitials: 'KJV', bookAbbreviation: 'KJV', bookName: 'KJV',
            bookCategory: 'BIBLE', bibleBookName: 'John', key: `John.${n}`, osisRef: `John.${n}`, annotateRef: '',
            v11n: 'KJVA', addChapter: true, chapterNumber: n, bookmarks: [], genericBookmarks: [], aiDocMarkers: [],
            ordinalRange: [n * 1000, n * 1000 + verses], originalOrdinalRange: [n * 1000, n * 1000 + verses],
            readingProgress: null, isNativeHtml: false, isMyDocument: false, isAiDocument: false,
            osisFragment: {
                key: `KJV--John.${n}`, keyName: `John ${n}`, bookInitials: 'KJV', bookAbbreviation: 'KJV',
                osisRef: `John.${n}`, v11n: 'KJVA', bookCategory: 'BIBLE', isNewTestament: true, features: {},
                ordinalRange: [n * 1000, n * 1000 + verses], language: 'en', direction: 'ltr', hasStrongs: false,
                xml: `<div>${Array.from({length: verses}, (_, i) =>
                    `<verse osisID="John.${n}.${i + 1}" verseOrdinal="${n * 1000 + i}">${'In the beginning was the Word. '.repeat(6)}</verse>`).join('')}</div>`,
            },
        });
        window.testRequests = {begin: 0, end: 0};
        window.testChapter = chapter;
        let first = 5, last = 5;
        const answer = (callId, n) => setTimeout(
            () => window.bibleView.response(callId, n >= 1 && n <= lastChapter ? chapter(n) : null), delay);
        window.androidBridge = {
            desktop: true,
            getActiveLanguages: () => '["en"]',
            postMessage(json) {
                const {method, args} = JSON.parse(json);
                if (method === 'requestMoreToEnd') { window.testRequests.end++; answer(args[0], ++last); }
                if (method === 'requestMoreToBeginning') { window.testRequests.begin++; answer(args[0], --first); }
            },
        };
    }, {lastChapter, verses, delay});
    await page.goto(origin);
    await page.waitForFunction(() => window.bibleViewDebug?.documents);
    await page.evaluate(() => {
        window.bibleViewDebug.config.infiniteScroll = true;
        window.bibleView.emit('clear_document');
        window.bibleView.emit('add_documents', window.testChapter(5));
        window.bibleView.emit('setup_content', {topOffset: 0, bottomOffset: 0, jumpToOrdinal: 5000});
    });
    await page.locator('#doc-chapter-5').waitFor();
    await settled(page);
    return page;
}

/** Waits until neither the position nor the loaded chapters have changed for half a second (or gives up after 4 s). */
async function settled(page) {
    await page.evaluate(async () => {
        const state = () => `${window.scrollY} ${document.documentElement.scrollHeight} ${window.testRequests.end} ${window.testRequests.begin}`;
        const start = Date.now();
        for (let last = state(), since = start; Date.now() - since < 500 && Date.now() - start < 4000;) {
            await new Promise(resolve => requestAnimationFrame(resolve));
            if (state() !== last) { last = state(); since = Date.now(); }
        }
    });
}

const view = page => page.evaluate(() => {
    const chapters = [...document.querySelectorAll('.bible-document')].map(el => {
        const rect = el.getBoundingClientRect();
        return {id: el.id, top: Math.round(rect.top), bottom: Math.round(rect.bottom)};
    });
    return {
        scrollY: window.scrollY, textEnd: document.getElementById('bottom').offsetTop, requests: window.testRequests,
        visible: chapters.filter(c => c.bottom > 0 && c.top < window.innerHeight), chapters: chapters.map(c => c.id),
    };
});

test('End shows the end of the text at once, and loads the next chapter below it', async () => {
    const page = await openBook({delay: 500});
    try {
        await page.keyboard.press('End');
        await page.waitForTimeout(250);
        const loading = await view(page);
        assert.deepEqual(loading.visible.map(c => c.id), ['doc-chapter-5'], JSON.stringify(loading));
        await settled(page);
        const loaded = await view(page);
        assert.ok(loaded.visible.some(c => c.id === 'doc-chapter-5'), JSON.stringify(loaded));
        assert.deepEqual(loaded.chapters, ['doc-chapter-5', 'doc-chapter-6']);
    } finally {
        await page.close();
    }
});

test('End shows text, not the empty space, at the end of the book and with infinite scroll off', async () => {
    for (const infiniteScroll of [true, false]) {
        const page = await openBook({lastChapter: 5});
        try {
            await page.evaluate(on => { window.bibleViewDebug.config.infiniteScroll = on; }, infiniteScroll);
            for (let i = 0; i < 2; i++) {
                await page.keyboard.press('End');
                await settled(page);
            }
            const end = await view(page);
            assert.deepEqual(end.visible.map(c => c.id), ['doc-chapter-5'], `${infiniteScroll}: ${JSON.stringify(end)}`);
        } finally {
            await page.close();
        }
    }
});

test('End loads the next chapters when the chapter is shorter than the view', async () => {
    const page = await openBook({verses: 4});
    try {
        await page.keyboard.press('End');
        await settled(page);
        const end = await view(page);
        assert.ok(end.chapters.length > 1, JSON.stringify(end));
        assert.ok(end.textEnd >= 600, JSON.stringify(end));
    } finally {
        await page.close();
    }
});

// Any other way into the empty space below the text: the scrollbar, a fast finger scroll, the wheel.
for (const [name, target] of [
    ['the very end of the page', () => document.documentElement.scrollHeight],
    ['just below the text, with the loading indicator in view', () => document.getElementById('bottom').offsetTop + 10],
]) {
    test(`a scroll to ${name} loads what fills the view and stops`, async () => {
        const page = await openBook({delay: 200});
        try {
            await page.evaluate(`window.scrollTo(0, (${target})())`);
            await settled(page);
            const end = await view(page);
            assert.ok(end.visible.length > 0, `blank page: ${JSON.stringify(end)}`);
            assert.ok(end.requests.end <= 2, `keeps loading: ${JSON.stringify(end)}`);
        } finally {
            await page.close();
        }
    });
}

test('Home loads the previous chapter and keeps the text in place', async () => {
    const page = await openBook();
    try {
        await page.keyboard.press('Home');
        await settled(page);
        const home = await view(page);
        assert.deepEqual(home.chapters, ['doc-chapter-4', 'doc-chapter-5']);
        const top = await page.evaluate(() => document.getElementById('doc-chapter-5').getBoundingClientRect().top);
        assert.ok(top >= 0 && top < 30, `chapter 5 moved to ${top}`);
    } finally {
        await page.close();
    }
});

test('Page Down reads on into the next chapter', async () => {
    const page = await openBook();
    try {
        for (let i = 0; i < 4; i++) {
            await page.keyboard.press('PageDown');
            await settled(page);
            const down = await view(page);
            assert.ok(down.visible.length > 0, `blank page: ${JSON.stringify(down)}`);
        }
        assert.ok((await view(page)).requests.end <= 2);
    } finally {
        await page.close();
    }
});

/** Opens the verse menu with a click on a verse, as a reader does (the window has to have been active for a moment). */
async function openVerseMenu(page) {
    await page.evaluate(() => window.bibleView.emit('set_active', {hasActiveIndicator: false, isActive: true}));
    await page.waitForTimeout(400);
    // The first click only clears the highlight of the verse the chapter was opened at.
    await page.mouse.click(200, 300);
    await page.waitForTimeout(400);
    await page.mouse.click(200, 300);
    await page.locator('#modals .modal-content').waitFor();
    await settled(page);
}

for (const [name, options, infiniteScroll] of [
    ['infinite scroll on', {}, true],
    ['infinite scroll off', {}, false],
    ['the last chapter of the book', {lastChapter: 5}, true],
]) {
    test(`End with the verse menu open shows text and keeps the menu, ${name}`, async () => {
        const page = await openBook(options);
        try {
            await page.evaluate(on => { window.bibleViewDebug.config.infiniteScroll = on; }, infiniteScroll);
            await openVerseMenu(page);
            await page.keyboard.press('End');
            await settled(page);
            const end = await view(page);
            assert.ok(end.scrollY > 0 && end.visible.some(c => c.id === 'doc-chapter-5'), JSON.stringify(end));
            assert.equal(await page.locator('#modals .modal-content').count(), 1, 'the menu closed');
        } finally {
            await page.close();
        }
    });
}

test('End with a button of the verse menu focused shows text, not the empty space', async () => {
    const page = await openBook({lastChapter: 5});
    try {
        await openVerseMenu(page);
        await page.locator('#modals .modal-action-button').first().focus();
        await page.keyboard.press('End');
        await settled(page);
        const end = await view(page);
        assert.deepEqual(end.visible.map(c => c.id), ['doc-chapter-5'], JSON.stringify(end));
    } finally {
        await page.close();
    }
});

test('End scrolls the text of a dialog that was clicked in, not the page behind it', async () => {
    const page = await openBook({lastChapter: 5});
    try {
        await openVerseMenu(page);
        // A dialog with a long text, such as a footnote's: a click on it gives nothing the focus.
        const box = await page.evaluate(() => {
            const box = document.createElement('div');
            box.style.cssText = 'position:fixed;top:100px;left:100px;width:300px;height:100px;overflow:auto;z-index:99;background:white';
            box.innerHTML = '<p>long text</p>'.repeat(40);
            document.getElementById('modals').append(box);
            const {left, top} = box.getBoundingClientRect();
            return {x: left + 20, y: top + 20};
        });
        await page.mouse.click(box.x, box.y);
        const before = await page.evaluate(() => window.scrollY);
        await page.keyboard.press('End');
        await page.waitForTimeout(800);
        const after = await page.evaluate(() => {
            const box = document.getElementById('modals').lastElementChild;
            return {page: window.scrollY, left: box.scrollHeight - box.clientHeight - box.scrollTop};
        });
        assert.deepEqual(after, {page: before, left: 0});
    } finally {
        await page.close();
    }
});

/** Adds a scrolling box of the given text to the open dialogs, as a footnote's, and clicks in it. */
async function clickScrollingBox(page, {scrolledToEnd}) {
    const point = await page.evaluate(scrolledToEnd => {
        const box = document.createElement('div');
        box.id = 'test-box';
        box.style.cssText = 'position:fixed;top:100px;left:100px;width:300px;height:100px;overflow:auto;z-index:99;background:white';
        box.innerHTML = '<p>long text</p>'.repeat(40);
        document.getElementById('modals').append(box);
        if (scrolledToEnd) box.scrollTop = box.scrollHeight;
        const {left, top} = box.getBoundingClientRect();
        return {x: left + 20, y: top + 20};
    }, scrolledToEnd);
    await page.mouse.click(point.x, point.y);
}

test('End at the end of a scrolled box in a dialog does not show the empty space below the text', async () => {
    const page = await openBook({lastChapter: 5});
    try {
        await openVerseMenu(page);
        await clickScrollingBox(page, {scrolledToEnd: true});
        await page.keyboard.press('End');
        await page.waitForTimeout(800);
        const end = await view(page);
        assert.deepEqual(end.visible.map(c => c.id), ['doc-chapter-5'], JSON.stringify(end));
    } finally {
        await page.close();
    }
});

/** Shows a StudyPad with one long text entry. */
async function showStudyPad(page) {
    await page.evaluate(() => {
        const label = {id: 'l', name: 'Pad', isRealLabel: true, style: {color: 0, isSpeak: false, isParagraphBreak: false,
            displayStyle: 'HIGHLIGHT', displayStyleWholeVerse: 'HIGHLIGHT', customIcon: null}};
        window.bibleView.emit('update_labels', [label]);
        window.bibleViewDebug.documents.splice(0, Infinity, {id: 'd', type: 'journal', label, bookmarks: [],
            genericBookmarks: [], bookmarkToLabels: [], genericBookmarkToLabels: [],
            journalTextEntries: [{id: 'e', type: 'journal', labelId: 'l', contentType: 'HTML', orderNumber: 0, indentLevel: 0,
                text: Array.from({length: 60}, (_, i) => `<div>line ${i}</div>`).join('')}]});
    });
    await page.locator('.notes-display').waitFor();
    await page.waitForTimeout(500);
}

test('End behind a blocking dialog with nothing to scroll does not move the page', async () => {
    const page = await openBook({lastChapter: 5});
    try {
        await showStudyPad(page);
        await page.locator('.menu.isText .journal-button').last().click();
        await page.locator('.journal-button [data-icon="trash"]').first().click();
        await page.locator('#modals .modal-content.blocking').waitFor();
        await settled(page);
        const before = await page.evaluate(() => window.scrollY);
        await page.keyboard.press('End');
        await page.waitForTimeout(800);
        assert.equal(await page.evaluate(() => window.scrollY), before);
    } finally {
        await page.close();
    }
});

test('End with a StudyPad text open for editing and the focus outside it does not show the empty space', async () => {
    const page = await openBook({lastChapter: 5});
    try {
        await showStudyPad(page);
        await page.locator('.notes-display').click({position: {x: 50, y: 50}});
        await page.locator('.pell-content').waitFor();
        await settled(page);
        // As after a click on other text.
        await page.evaluate(() => document.activeElement.blur());
        const before = await page.evaluate(() => window.scrollY);
        await page.keyboard.press('End');
        await page.waitForTimeout(800);
        assert.equal(await page.locator('.pell-content').count(), 1, 'the editor closed');
        assert.equal(await page.evaluate(() => window.scrollY), before);
    } finally {
        await page.close();
    }
});
