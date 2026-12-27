import assert from 'node:assert/strict';
import {after, before, test} from 'node:test';
import {chromium} from 'playwright';
import {createServer} from 'vite';

// #4399: a note while the keyboard still composes a word (the word is underlined), with Chromium's own composition.
// jsdom has none: it cannot show that a write to the field ends the word, or in which order the events come.
// Run: CHROMIUM_PATH=/opt/google/chrome/chrome node --test tests/note-composition.browser.mjs
let server;
let browser;
let origin;
before(async () => {
    server = await createServer({define: {'process.env.NODE_ENV': JSON.stringify('debug')}, server: {port: 0}});
    await server.listen();
    origin = server.resolvedUrls.local[0];
    browser = await chromium.launch({executablePath: process.env.CHROMIUM_PATH, headless: true});
});
after(async () => {
    await browser?.close();
    await server?.close();
});

const FIELD = {HTML: '.pell-content', MARKDOWN: 'textarea.md-content'};

const note = (format, notes) => ({
    id: 'note', type: 'bookmark', labels: [], bookmarkToLabels: [], hasNote: true, notes, notesContentType: format,
    ordinalRange: [1, 1], originalOrdinalRange: [1, 1], verseRangeAbbreviated: 'Luke 1:46', verseRangeOnlyNumber: '1:46',
    osisRef: 'Luke.1.46', v11n: 'KJVA', text: 'My soul magnifies the Lord', fullText: 'My soul magnifies the Lord',
    bookInitials: 'KJV', wholeVerse: true,
});

/**
 * Opens the note "one" for editing, with the caret at its end, and gives [run] the page and `compose`, which makes the
 * underlined word of the keyboard. The native bridge records its calls and, like the app, sends every saved note back.
 */
async function withNote(format, run) {
    const page = await browser.newPage({viewport: {width: 360, height: 640}, isMobile: true, hasTouch: true});
    try {
        await page.addInitScript(() => {
            window.saves = [];
            window.androidBridge = {
                postMessage: json => {
                    const {method, args} = JSON.parse(json);
                    if (method !== 'saveBookmarkNote') return;
                    window.saves.push(args[1]);
                    setTimeout(() => window.bibleView.emit('add_or_update_bookmarks', [{...window.note, notes: args[1]}]), 20);
                },
                getActiveLanguages: () => '["en"]',
            };
        });
        await page.goto(`${origin}?lang=en-US`, {timeout: 120000});
        await page.waitForFunction(() => window.bibleView?.emit && window.bibleViewDebug?.documents, null, {timeout: 120000});
        await page.evaluate(bookmark => {
            window.note = bookmark;
            window.bibleView.emit('add_or_update_bookmarks', [bookmark]);
            window.bibleView.emit('bookmark_clicked', bookmark.id, {openNotes: true});
        }, note(format, 'one'));
        await page.locator('.modal-content .notes-display').click();
        const field = page.locator(FIELD[format]);
        await field.waitFor();
        await field.evaluate(el => {
            el.focus();
            if (el.value !== undefined) el.setSelectionRange(el.value.length, el.value.length);
            else { getSelection().selectAllChildren(el); getSelection().collapseToEnd(); }
            window.events = [];
            for (const type of ['compositionstart', 'compositionend']) el.addEventListener(type, () => window.events.push(type));
        });
        const cdp = await page.context().newCDPSession(page);
        const compose = text => cdp.send('Input.imeSetComposition', {text, selectionStart: text.length, selectionEnd: text.length});
        const commit = text => cdp.send('Input.insertText', {text});
        await run({page, field, compose, commit});
    } finally {
        await page.close();
    }
}

const saves = page => page.evaluate(() => window.saves);
const events = page => page.evaluate(() => window.events);
const textOf = field => field.evaluate(el => el.value ?? el.innerText);
/** The caret's distance from the end of the text. */
const caretFromEnd = field => field.evaluate(el => el.value !== undefined
    ? el.value.length - el.selectionStart : getSelection().anchorNode.length - getSelection().anchorOffset);

for (const format of Object.keys(FIELD)) {
    test(`${format}: a word is composed over several saves without being interrupted`, async () => {
        await withNote(format, async ({page, field, compose, commit}) => {
            await compose('w');
            await compose('wo');
            await page.waitForFunction(() => window.saves.length === 1, null, {timeout: 5000});
            await compose('wor');
            await page.waitForTimeout(200);
            assert.deepEqual(await events(page), ['compositionstart'], 'the word is still being composed');
            await compose('word');
            assert.equal(await textOf(field), 'oneword');
            assert.equal(await caretFromEnd(field), 0);
            await commit('word');
            assert.deepEqual(await events(page), ['compositionstart', 'compositionend']);
            await page.waitForFunction(() => window.saves.length === 2, null, {timeout: 5000});
            assert.equal(await textOf(field), 'oneword');
            assert.equal((await saves(page)).at(-1), 'oneword');
        });
    });

    test(`${format}: the X saves the word that is still being composed`, async () => {
        await withNote(format, async ({page, compose}) => {
            await compose('wor');
            await page.locator('.pell-button.end').tap();
            await page.locator('.modal-content .notes-display').waitFor();
            assert.equal((await saves(page)).length, 1);
            assert.equal((await saves(page))[0], 'onewor');
        });
    });
}

test('MARKDOWN: undo and the toolbar work in the middle of a word', async () => {
    await withNote('MARKDOWN', async ({page, field, compose, commit}) => {
        const buttons = page.locator('.pell-actionbar > .pell-button');
        await compose('wor');
        await buttons.nth(1).tap(); // unordered list
        await page.waitForTimeout(100);
        assert.equal(await textOf(field), '- onewor');
        await commit('d');
        assert.equal(await textOf(field), '- oneword');
        await page.waitForTimeout(900);
        await compose('x');
        await buttons.nth(2).tap(); // undo
        await page.waitForTimeout(100);
        assert.equal(await textOf(field), '- oneword');
        await buttons.nth(3).tap(); // redo
        await page.waitForTimeout(100);
        assert.equal(await textOf(field), '- onewordx');
    });
});
