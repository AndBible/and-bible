import assert from 'node:assert/strict';
import {after, before, describe, test} from 'node:test';
import {chromium} from 'playwright';
import {createServer} from 'vite';

// The text cursor follows layout, which jsdom does not have: run the real page in Chromium (#4461).
// Run: CHROMIUM_PATH=/opt/google/chrome/chrome node --test tests/note-editor-caret.browser.mjs
let server;
let browser;
let context;
let origin;
before(async () => {
    server = await createServer({define: {'process.env.NODE_ENV': JSON.stringify('debug')}, server: {port: 0}});
    await server.listen();
    origin = server.resolvedUrls.local[0];
    browser = await chromium.launch({executablePath: process.env.CHROMIUM_PATH, headless: true, args: ['--no-sandbox']});
    context = await browser.newContext({viewport: {width: 360, height: 640}, isMobile: true, hasTouch: true});
    const page = await context.newPage();
    await page.goto(`${origin}?lang=en-US`, {timeout: 120000});
    await page.waitForFunction(() => window.bibleView?.emit, null, {timeout: 120000});
    await page.close();
});
after(async () => {
    await browser?.close();
    await server?.close();
});

/** Shows [notes] in the bookmark's window ('modal') or in My Notes ('myNotes'), not yet open for editing. */
async function withNote(notes, place, run) {
    const page = await context.newPage();
    try {
        await page.goto(`${origin}?lang=en-US`);
        await page.waitForFunction(() => window.bibleView?.emit && window.bibleViewDebug?.documents);
        await page.evaluate(([notes, place]) => {
            const bookmark = {
                id: 'note', type: 'bookmark', labels: [], bookmarkToLabels: [], hasNote: true, notes, notesContentType: 'HTML',
                ordinalRange: [1, 1], originalOrdinalRange: [1, 1], verseRangeAbbreviated: 'Luke 1:46',
                verseRangeOnlyNumber: '1:46', osisRef: 'Luke.1.46', v11n: 'KJVA', text: 'My soul', fullText: 'My soul',
                bookInitials: 'KJV', wholeVerse: true,
            };
            const {documents} = window.bibleViewDebug;
            if (place === 'myNotes') {
                documents.splice(0, Infinity, {id: 'd', type: 'notes', bookmarks: [bookmark], verseRange: 'Luke 1', ordinalRange: [1, 80]});
            } else {
                window.bibleView.emit('add_or_update_bookmarks', [bookmark]);
                window.bibleView.emit('bookmark_clicked', bookmark.id, {openNotes: true});
            }
        }, [notes, place]);
        const shown = page.locator(place === 'modal' ? '.modal-content .notes-display' : '.notes-display').first();
        await shown.waitFor();
        await page.waitForTimeout(500);
        await run(page, shown);
    } finally {
        await page.close();
    }
}

/** Taps [dx] px right of the end of the text of [selector] number [index] in [shown], scrolling it into view first. */
async function tapEndOf(page, shown, selector, index, dx = 20) {
    const line = shown.locator(selector).nth(index);
    await line.scrollIntoViewIfNeeded();
    const point = await line.evaluate((el, dx) => {
        const range = document.createRange();
        range.selectNodeContents(el);
        const rect = [...range.getClientRects()].pop() ?? el.getBoundingClientRect();
        return {x: Math.min(rect.right + dx, el.getBoundingClientRect().right - 2), y: rect.top + rect.height / 2};
    }, dx);
    await page.touchscreen.tap(point.x, point.y);
}

/** Types a marker at the cursor and returns the lines of the edited note. */
async function typeMarker(page) {
    const field = page.locator('.pell-content');
    await field.waitFor();
    await page.waitForTimeout(200);
    await page.keyboard.type('#');
    return field.evaluate(el => [...el.children].map(line => line.textContent));
}

const LINES = '<div>first line</div><div>second line</div><div><br></div><div>last <b>bold</b> line</div>';

for (const place of ['modal', 'myNotes']) {
    describe(`a note tapped open for editing in ${place}`, () => {
        test('puts the cursor at the end of the tapped line', () => withNote(LINES, place, async (page, shown) => {
            await tapEndOf(page, shown, 'div > div', 1);
            assert.deepEqual(await typeMarker(page), ['first line', 'second line#', '', 'last bold line']);
        }));

        test('puts the cursor on a tapped empty line', () => withNote(LINES, place, async (page, shown) => {
            await tapEndOf(page, shown, 'div > div', 2);
            assert.deepEqual(await typeMarker(page), ['first line', 'second line', '#', 'last bold line']);
        }));

        test('puts the cursor at the tapped character, also inside formatting', () => withNote(LINES, place, async (page, shown) => {
            const point = await shown.locator('b').evaluate(el => {
                const range = document.createRange();
                range.setStart(el.firstChild, 2);
                range.setEnd(el.firstChild, 3);
                const rect = range.getBoundingClientRect();
                return {x: rect.left + 1, y: rect.top + rect.height / 2};
            });
            await page.touchscreen.tap(point.x, point.y);
            assert.equal((await typeMarker(page))[3], 'last bo#ld line');
        }));

        test('shows the cursor of a line far down a long note', () => {
            const notes = Array.from({length: 60}, (_, i) => `<div>line ${i}</div>`).join('');
            return withNote(notes, place, async (page, shown) => {
                await tapEndOf(page, shown, 'div > div', 50);
                await page.locator('.pell-content').waitFor();
                await page.waitForTimeout(200);
                // Before typing: typing scrolls to the cursor by itself.
                const visible = await page.evaluate(() => {
                    const caret = window.getSelection().getRangeAt(0).getClientRects()[0];
                    const field = document.querySelector('.pell-content').getBoundingClientRect();
                    return caret.top >= field.top - 1 && caret.bottom <= field.bottom + 1
                        && caret.top >= 0 && caret.bottom <= window.innerHeight;
                });
                assert.ok(visible, 'the cursor is out of sight');
                assert.equal((await typeMarker(page))[50], 'line 50#');
            });
        });
    });
}

test('a new note opens with the cursor at the end of its text', () => withNote(LINES, 'modal', async (page, shown) => {
    // Without a tapped place: a click that a script makes has no coordinates inside the note.
    await shown.evaluate(el => el.click());
    assert.equal((await typeMarker(page))[3], 'last bold line#');
}));

// Lines split by <br> only, as in imported notes: a cursor on an empty one has no rectangle of its own.
for (const place of ['modal', 'myNotes']) {
    test(`shows the cursor of an empty <br> line far down a long note in ${place}`, () => {
        const notes = Array.from({length: 60}, (_, i) => `line ${i}<br>${i === 50 ? '<br>' : ''}`).join('');
        return withNote(notes, place, async (page, shown) => {
            const br = shown.locator('br').nth(51);
            await br.scrollIntoViewIfNeeded();
            const point = await br.evaluate(el => {
                const rect = el.getBoundingClientRect();
                return {x: rect.left + 30, y: rect.top + rect.height / 2};
            });
            await page.touchscreen.tap(point.x, point.y);
            await page.locator('.pell-content').waitFor();
            await page.waitForTimeout(200);
            const visible = await page.evaluate(() => {
                const {startContainer, startOffset} = window.getSelection().getRangeAt(0);
                const line = startContainer.childNodes[startOffset].getBoundingClientRect();
                const field = document.querySelector('.pell-content').getBoundingClientRect();
                return line.top >= field.top - 1 && line.bottom <= field.bottom + 1
                    && line.top >= 0 && line.bottom <= window.innerHeight;
            });
            assert.ok(visible, 'the cursor is out of sight');
            await page.keyboard.type('#');
            assert.match(await page.locator('.pell-content').innerText(), /line 50\n#\nline 51/);
        });
    });
}

/** Whether the cursor is inside the editing field and the view. */
const cursorInView = page => page.evaluate(() => {
    const caret = window.getSelection().getRangeAt(0).getClientRects()[0];
    const field = document.querySelector('.pell-content').getBoundingClientRect();
    const state = {caret: [caret.top, caret.bottom], field: [field.top, field.bottom], height: window.innerHeight};
    return {state, visible: caret.top >= field.top - 1 && caret.bottom <= field.bottom + 1
        && caret.top >= 0 && caret.bottom <= window.innerHeight};
});

const LONG = Array.from({length: 60}, (_, i) => `<div>line ${i}</div>`).join('');

/** Waits for the note to stand still after the view changed its size. */
const settled = page => page.waitForTimeout(800);

test('keeps the cursor of a low tapped line above the keyboard, and stays put when the keyboard closes',
    () => withNote(LONG, 'modal', async (page, shown) => {
        // The lowest line that the window shows: the keyboard will cover it.
        const index = await shown.evaluate(el => {
            let box = el;
            while (box && getComputedStyle(box).overflowY !== 'auto') box = box.parentElement;
            const bottom = Math.min((box ?? el).getBoundingClientRect().bottom, window.innerHeight);
            return [...el.querySelectorAll('div > div')].findLastIndex(line => line.getBoundingClientRect().bottom <= bottom);
        });
        await tapEndOf(page, shown, 'div > div', index);
        const field = page.locator('.pell-content');
        await field.waitFor();
        await settled(page);
        // The reading host shrinks the WebView for the keyboard.
        await page.setViewportSize({width: 360, height: 360});
        await settled(page);
        const shrunk = await cursorInView(page);
        assert.ok(shrunk.visible, `the cursor is out of sight: ${JSON.stringify(shrunk.state)}`);

        await field.evaluate(el => { el.scrollTop = 0; });
        await page.setViewportSize({width: 360, height: 640});
        await settled(page);
        assert.equal(await field.evaluate(el => el.scrollTop), 0, 'a field that grows moved back to the cursor');
    }));

for (const format of ['HTML', 'MARKDOWN']) {
    test(`shows the cursor and toolbar of a long ${format} StudyPad text opened with its edit button`, async () => {
        const page = await context.newPage();
        try {
            await page.goto(`${origin}?lang=en-US`);
            await page.waitForFunction(() => window.bibleView?.emit && window.bibleViewDebug?.documents);
            await page.evaluate(([text, format]) => {
                window.bibleView.emit('set_active', {hasActiveIndicator: false, isActive: true});
                window.bibleView.emit('set_config',
                    {config: {}, appSettings: {disableClickToEdit: true, disableAnimations: true, bottomOffset: 100}, initial: true});
                const label = {id: 'l', name: 'Pad', isRealLabel: true, style: {color: 0, isSpeak: false, isParagraphBreak: false,
                    displayStyle: 'HIGHLIGHT', displayStyleWholeVerse: 'HIGHLIGHT', customIcon: null}};
                window.bibleView.emit('update_labels', [label]);
                window.bibleViewDebug.documents.splice(0, Infinity, {id: 'd', type: 'journal', label, bookmarks: [],
                    genericBookmarks: [], bookmarkToLabels: [], genericBookmarkToLabels: [],
                    journalTextEntries: [{id: 'e', type: 'journal', labelId: 'l', text, contentType: format, orderNumber: 0,
                        indentLevel: 0}]});
            }, [format === 'HTML' ? LONG : Array.from({length: 60}, (_, i) => `line ${i}`).join('\n\n'), format]);
            await page.locator('.notes-display').waitFor();
            await page.waitForTimeout(500);
            await page.locator('.menu.isText .journal-button').last().click();
            await page.locator('.journal-button [data-icon="edit"], .journal-button [data-icon="pen-to-square"]').first().click();
            const field = page.locator(format === 'HTML' ? '.pell-content' : 'textarea.md-content');
            await field.waitFor();
            await settled(page);
            // The cursor is at the end of the text. No on-screen keyboard opens to resize the view: its line and the
            // toolbar below it have to be above the bottom bar at once.
            const opened = await field.evaluate(el => ({
                cursorAtEnd: el.tagName !== 'TEXTAREA' || el.selectionEnd === el.value.length,
                field: el.getBoundingClientRect().bottom,
                toolbar: document.querySelector('.pell-actionbar').getBoundingClientRect().bottom,
                visibleBottom: window.innerHeight - 100,
            }));
            assert.ok(opened.cursorAtEnd && opened.field <= opened.visibleBottom + 1 && opened.toolbar <= opened.visibleBottom + 1,
                `the end of the text or the toolbar is out of sight: ${JSON.stringify(opened)}`);
        } finally {
            await page.close();
        }
    });
}

test('follows the moving end of a long selection when the keyboard opens', () => withNote(LONG, 'modal', async (page, shown) => {
    await tapEndOf(page, shown, 'div > div', 2);
    const field = page.locator('.pell-content');
    await field.waitFor();
    await settled(page);
    await field.evaluate(el => {
        window.getSelection().setBaseAndExtent(el.children[5].firstChild, 0, el.children[50].firstChild, 4);
        el.scrollTop += el.children[50].getBoundingClientRect().bottom - el.getBoundingClientRect().bottom;
    });
    await page.setViewportSize({width: 360, height: 360});
    await settled(page);
    const end = await field.evaluate(el => {
        const line = el.children[50].getBoundingClientRect(), box = el.getBoundingClientRect();
        return {line: [line.top, line.bottom], field: [box.top, box.bottom]};
    });
    assert.ok(end.line[0] >= end.field[0] - 1 && end.line[1] <= end.field[1] + 1, JSON.stringify(end));
}));

for (const paragraph of [20, 55]) test(`a tap on paragraph ${paragraph} of a long inline Markdown note does not move the page before the keyboard opens`, async () => {
    const page = await context.newPage();
    try {
        await page.goto(`${origin}?lang=en-US`);
        await page.waitForFunction(() => window.bibleView?.emit && window.bibleViewDebug?.documents);
        await page.evaluate(text => {
            window.bibleView.emit('set_active', {hasActiveIndicator: false, isActive: true});
            const label = {id: 'l', name: 'Pad', isRealLabel: true, style: {color: 0, isSpeak: false, isParagraphBreak: false,
                displayStyle: 'HIGHLIGHT', displayStyleWholeVerse: 'HIGHLIGHT', customIcon: null}};
            window.bibleView.emit('update_labels', [label]);
            window.bibleViewDebug.documents.splice(0, Infinity, {id: 'd', type: 'journal', label, bookmarks: [],
                genericBookmarks: [], bookmarkToLabels: [], genericBookmarkToLabels: [],
                journalTextEntries: [{id: 'e', type: 'journal', labelId: 'l', text, contentType: 'MARKDOWN', orderNumber: 0,
                    indentLevel: 0}]});
        }, Array.from({length: 60}, (_, i) => `line ${i}`).join('\n\n'));
        const shown = page.locator('.notes-display');
        await shown.waitFor();
        await page.waitForTimeout(500);
        await shown.locator('p').nth(paragraph).scrollIntoViewIfNeeded();
        const before = await page.evaluate(() => window.scrollY);
        await tapEndOf(page, shown, 'p', paragraph);
        await page.locator('textarea.md-content').waitFor();
        await settled(page);
        const after = await page.evaluate(() => window.scrollY);
        assert.ok(Math.abs(after - before) < 5, `the page jumped from ${before} to ${after}`);
        await page.setViewportSize({width: 360, height: 360});
        await settled(page);
        const line = await page.locator('textarea.md-content').evaluate(el => el.getBoundingClientRect().bottom);
        assert.ok(line > 0 && line <= 360, `the cursor at the end is out of sight: ${line}`);
    } finally {
        await page.setViewportSize({width: 360, height: 640});
        await page.close();
    }
});
