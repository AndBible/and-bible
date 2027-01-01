import assert from 'node:assert/strict';
import {after, before, test} from 'node:test';
import {chromium} from 'playwright';
import {createServer} from 'vite';

// A double click's word and Selection.toString() follow the engine and layout, which jsdom does not have (#4457).
// Run: CHROMIUM_PATH=/opt/google/chrome/chrome node --test tests/selection-marks.browser.mjs
let server;
let browser;
let page;
before(async () => {
    server = await createServer({define: {'process.env.NODE_ENV': JSON.stringify('debug')}, server: {port: 0}});
    await server.listen();
    browser = await chromium.launch({executablePath: process.env.CHROMIUM_PATH, headless: true, args: ['--no-sandbox']});
    page = await browser.newPage({viewport: {width: 600, height: 640}});
    await page.goto(`${server.resolvedUrls.local[0]}?lang=en-US`, {timeout: 120000});
    await page.waitForFunction(() => window.bibleView?.emit && window.bibleViewDebug?.documents, null, {timeout: 120000});
    await page.evaluate(() => {
        const {config, documents} = window.bibleViewDebug;
        config.showXrefs = true;
        config.showFootNotes = true;
        config.showVerseNumbers = true;
        config.showStrongs = true;
        config.strongsMode = 2;
        const verse = (n, text) => `<verse osisID="John.3.${n}" verseOrdinal="${n}">${text}</verse> `;
        documents.splice(0, Infinity, {
            id: 'd', type: 'bible', bookInitials: 'ESV', bookCategory: 'BIBLE', bookAbbreviation: 'ESV', bookName: 'John',
            key: 'ESV--John.3', v11n: 'KJVA', osisRef: 'John.3', annotateRef: 'John.3', genericBookmarks: [], bookmarks: [], aiDocMarkers: [],
            ordinalRange: [29, 30], originalOrdinalRange: [29, 30], readingProgress: null, addChapter: false, chapterNumber: 3,
            osisFragment: {
                xml: '<div>' + verse(29, 'The friend <note type="crossReference" n="k">ref</note>rejoices greatly. ' +
                        'My <w lemma="strong:G5479">joy</w><note type="x-footnote" n="f">foot</note> is complete.') +
                    verse(30, 'He must increase.') + '</div>',
                originalXml: null, key: 'ESV--John.3', keyName: 'John 3', v11n: 'KJVA', bookCategory: 'BIBLE',
                bookInitials: 'ESV', bookAbbreviation: 'ESV', osisRef: 'John.3', isNewTestament: true, features: {},
                ordinalRange: [29, 30], language: 'en', direction: 'ltr', hasStrongs: true,
            },
        });
    });
    await page.locator('.noteHandle').first().waitFor();
    await page.locator('.strongs').first().waitFor();
    await page.waitForTimeout(500);
});
after(async () => {
    await browser?.close();
    await server?.close();
});

/** The point in the middle of [word] in the text. */
const pointOf = word => page.evaluate(word => {
    const walker = document.createTreeWalker(document.querySelector('.document'), NodeFilter.SHOW_TEXT);
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
        const at = node.data.indexOf(word);
        if (at < 0) continue;
        const range = document.createRange();
        range.setStart(node, at);
        range.setEnd(node, at + word.length);
        const rect = range.getBoundingClientRect();
        return {x: rect.left + rect.width / 2, y: rect.top + rect.height / 2};
    }
}, word);

const selected = () => page.evaluate(() => window.bibleView.querySelection());

test('a double-clicked word has no cross reference mark in it', async () => {
    const {x, y} = await pointOf('rejoices');
    await page.mouse.dblclick(x, y);
    assert.match(await page.evaluate(() => window.getSelection().toString()), /k/, 'the mark is not in the selection');
    const selection = await selected();
    assert.equal(selection.text, 'rejoices');
    // The offsets that bookmarks, Copy and Share cut the text with stay as they are.
    assert.equal(selection.endOffset - selection.startOffset >= 'rejoices'.length, true);
});

test('a selection over marks, numbers and verses keeps only the text, line breaks as before', async () => {
    await page.evaluate(() => {
        const range = document.createRange();
        const verses = document.querySelectorAll('.document .ordinal');
        range.setStartBefore(verses[0]);
        range.setEndAfter(verses[verses.length - 1]);
        const selection = window.getSelection();
        selection.removeAllRanges();
        selection.addRange(range);
    });
    const {text} = await selected();
    assert.equal(text.replace(/\s+/g, ' '), 'The friend rejoices greatly. My joy is complete. He must increase.');
    assert.equal(await page.evaluate(() => [...document.querySelectorAll('.noteHandle')].every(n => n.getClientRects().length)), true,
        'the marks are shown again');
});

test('a selection of a mark alone is still that mark', async () => {
    await page.evaluate(() => {
        const range = document.createRange();
        range.selectNodeContents(document.querySelector('.noteHandle'));
        const selection = window.getSelection();
        selection.removeAllRanges();
        selection.addRange(range);
    });
    assert.equal((await selected()).text ?? await selected(), 'k');
});

// Chromium's scroll anchoring puts a box back by itself; WebKit has none.
test('reading the text does not move a box that is scrolled to its end', async () => {
    const moved = await page.evaluate(() => {
        const box = document.querySelector('.document');
        // Marks as wide as their lines, so that hiding them makes the text much shorter.
        const style = document.head.appendChild(document.createElement('style'));
        style.textContent = '.document { height: 200px; overflow: auto; overflow-anchor: none; } '
            + '.noteHandle { display: block; height: 400px; }';
        box.scrollTop = box.scrollHeight;
        const before = box.scrollTop;
        const range = document.createRange();
        range.selectNodeContents(box);
        const selection = window.getSelection();
        selection.removeAllRanges();
        selection.addRange(range);
        window.bibleView.querySelection();
        const after = box.scrollTop;
        style.remove();
        return {before, after};
    });
    assert.ok(moved.before > 0, 'the box does not scroll');
    assert.equal(moved.after, moved.before);
});
