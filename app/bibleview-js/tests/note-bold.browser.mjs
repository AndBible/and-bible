/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

import assert from 'node:assert/strict';
import {after, before, describe, test} from 'node:test';
import {chromium} from 'playwright';
import {createServer} from 'vite';

// Android's sans-serif-medium (and -black, -thin, -condensed-medium) has one weight, and the WebView draws bold in it
// with the glyphs of normal text. A web font that claims every weight with one face makes desktop Chromium do the same.
// Run: CHROMIUM_PATH=/opt/google/chrome/chrome node --test tests/note-bold.browser.mjs
const ONE_WEIGHT = 'sans-serif-medium';
const FACE = `@font-face { font-family: "${ONE_WEIGHT}"; font-weight: 100 900;
    src: local("DejaVu Sans"), local("Liberation Sans"), local("Noto Sans"), local("Arial"); }`;
const WORD = 'Hamburgefonstiv';

let server;
let browser;
let context;
let origin;
before(async () => {
    server = await createServer({define: {'process.env.NODE_ENV': JSON.stringify('debug')}, server: {port: 0}});
    await server.listen();
    origin = server.resolvedUrls.local[0];
    browser = await chromium.launch({executablePath: process.env.CHROMIUM_PATH, headless: true, args: ['--no-sandbox']});
    context = await browser.newContext({viewport: {width: 360, height: 640}, deviceScaleFactor: 3, isMobile: true, hasTouch: true});
    // Vite transforms every module on the first load; do it once, outside the tests' own timeouts.
    const page = await context.newPage();
    await page.goto(`${origin}?lang=en-US`, {timeout: 120000});
    await page.waitForFunction(() => window.bibleView?.emit, null, {timeout: 120000});
    await page.close();
});
after(async () => {
    await browser?.close();
    await server?.close();
});

/** Opens a page in [fontFamily] with [notes] in the bookmark's window ('modal') or in My Notes ('myNotes'). */
async function withNote({fontFamily, notes, place = 'modal', format = 'HTML', theme = {}}, run) {
    const page = await context.newPage();
    try {
        await page.addInitScript(() => {
            window.calls = [];
            window.androidBridge = {
                postMessage: json => { const {method, args} = JSON.parse(json); window.calls.push([method, ...args]); },
                getActiveLanguages: () => '["en"]',
            };
        });
        await page.goto(`${origin}?lang=en-US`);
        await page.waitForFunction(() => window.bibleView?.emit && window.bibleViewDebug?.documents);
        await page.addStyleTag({content: FACE});
        await page.evaluate(([notes, place, format, fontFamily, theme, word]) => {
            const bookmark = {
                id: 'note', type: 'bookmark', labels: [], bookmarkToLabels: [], hasNote: true, notes, notesContentType: format,
                ordinalRange: [1, 1], originalOrdinalRange: [1, 1], verseRangeAbbreviated: 'Luke 1:46', verseRangeOnlyNumber: '1:46',
                osisRef: 'Luke.1.46', v11n: 'KJVA', text: 'My soul', fullText: 'My soul', bookInitials: 'KJV', wholeVerse: true,
                osisFragment: {
                    xml: `<div><hi type="bold"><hi type="italic">${word}</hi></hi> <hi type="italic">${word}</hi></div>`, originalXml: null,
                    key: 'KJV--Luke.1.46', keyName: 'Luke 1:46', v11n: 'KJVA', bookCategory: 'BIBLE', bookInitials: 'KJV',
                    bookAbbreviation: 'KJV', osisRef: 'Luke.1.46', isNewTestament: true, features: {}, ordinalRange: [1, 1],
                    language: 'en', direction: 'ltr', hasStrongs: false,
                },
            };
            const {config, appSettings, documents} = window.bibleViewDebug;
            config.fontFamily = fontFamily;
            Object.assign(appSettings, theme);
            if (place === 'myNotes') {
                documents.splice(0, Infinity, {id: 'd', type: 'notes', bookmarks: [bookmark], verseRange: 'Luke 1', ordinalRange: [1, 80]});
            } else {
                window.bibleView.emit('add_or_update_bookmarks', [bookmark]);
                window.bibleView.emit('bookmark_clicked', bookmark.id, {openNotes: true});
            }
        }, [notes, place, format, fontFamily, theme, WORD]);
        const shown = page.locator(place === 'modal' ? '.modal-content .notes-display' : '.notes-display').first();
        await shown.waitFor();
        await page.evaluate(() => document.fonts.ready);
        await run(page, shown);
    } finally {
        await page.close();
    }
}

/** How much the text of [locator] differs from its background, summed over its pixels. */
async function ink(page, locator) {
    const png = (await locator.screenshot({animations: 'disabled', caret: 'hide'})).toString('base64');
    return page.evaluate(async png => {
        const image = new Image();
        image.src = `data:image/png;base64,${png}`;
        await image.decode();
        const canvas = document.createElement('canvas');
        canvas.width = image.width;
        canvas.height = image.height;
        const context = canvas.getContext('2d');
        context.drawImage(image, 0, 0);
        const {data} = context.getImageData(0, 0, image.width, image.height);
        let sum = 0;
        for (let i = 0; i < data.length; i += 4) sum += Math.abs(data[i + 1] - data[1]);
        return sum;
    }, png);
}

async function assertBoldVisible(page, normal, bold) {
    const ratio = await ink(page, bold) / await ink(page, normal);
    assert.ok(ratio > 1.2, `bold / normal ink = ${ratio.toFixed(3)}`);
}

const HTML = `<div><span>${WORD}</span></div><div><b>${WORD}</b></div>`;
const MARKDOWN = `*${WORD}*\n\n***${WORD}***`;
const THEMES = {
    light: {},
    dark: {nightMode: true},
    monochrome: {monochromeMode: true},
    'dark monochrome': {monochromeMode: true, nightMode: true},
};

describe('bold in a font family of one weight', {concurrency: 3}, () => {
    test('the test font draws bold with the glyphs of normal text', () => withNote({fontFamily: ONE_WEIGHT, notes: HTML}, async (page, shown) => {
        await page.addStyleTag({content: 'b { -webkit-text-stroke-width: 0 !important }'});
        assert.equal(await ink(page, shown.locator('b')), await ink(page, shown.locator('span')));
    }));

    for (const [name, theme] of Object.entries(THEMES)) {
        for (const place of ['modal', 'myNotes']) {
            test(`${name}, ${place}: is visible in the saved note and in the editor`, () => withNote({fontFamily: ONE_WEIGHT, notes: HTML, place, theme}, async (page, shown) => {
                await assertBoldVisible(page, shown.locator('span'), shown.locator('b'));
                await shown.click();
                const editor = page.locator('.pell-content');
                await editor.waitFor();
                await assertBoldVisible(page, editor.locator('span'), editor.locator('b'));
            }));
        }
    }

    test('B makes the selected word, and the text typed after it, visibly bold and saves it', () =>
        withNote({fontFamily: ONE_WEIGHT, notes: `<div><span>${WORD}</span></div><div>${WORD}</div>`, place: 'myNotes'}, async (page, shown) => {
            await shown.click();
            const editor = page.locator('.pell-content');
            await editor.evaluate(el => getSelection().selectAllChildren(el.lastChild));
            const button = page.locator('.pell-button[title="Bold"]');
            await button.click();
            assert.match(await button.getAttribute('class'), /pell-button-selected/);
            await editor.evaluate(el => { getSelection().selectAllChildren(el.lastChild); getSelection().collapseToEnd(); });
            await button.click();
            await page.keyboard.press('Enter');
            await button.click();
            await page.keyboard.type(WORD);
            await editor.evaluate(el => getSelection().collapse(el, 0));
            const bold = editor.locator('b');
            assert.equal(await bold.count(), 2, await editor.innerHTML());
            for (const i of [0, 1]) await assertBoldVisible(page, editor.locator('span').first(), bold.nth(i));
            await page.locator('.pell-button.end').click();
            const saved = await page.evaluate(() => window.calls.filter(c => c[0] === 'saveBookmarkNote').at(-1)[2]);
            assert.equal(saved.match(new RegExp(`<b>${WORD}</b>`, 'g'))?.length, 2, saved);
        }));

    test('is visible in a Markdown note', () => withNote({fontFamily: ONE_WEIGHT, notes: MARKDOWN, format: 'MARKDOWN'}, async (page, shown) => {
        await assertBoldVisible(page, shown.locator('p:first-child em'), shown.locator('p:last-child em'));
    }));

    test('titles and bold words of the Bible text are visible too, also in the bookmark window', () =>
        withNote({fontFamily: ONE_WEIGHT, notes: HTML}, async page => {
            await page.locator('.modal-content .modal-action-button', {has: page.locator('[data-icon="circle-info"], [data-icon="info-circle"]')}).click();
            const verse = page.locator('.modal-content .info [id^="frag-"]');
            await verse.locator('.hi-bold').waitFor();
            await assertBoldVisible(page, verse.locator('.hi-italic').last(), verse.locator('.hi-bold'));
            const strokes = await page.evaluate(() => ['<h3>x</h3>', '<span class="hi-bold">x</span>', '<i>x</i>'].map(html => {
                const host = document.querySelector('#content').appendChild(document.createElement('div'));
                host.innerHTML = html;
                return parseFloat(getComputedStyle(host.firstChild).webkitTextStrokeWidth) > 0;
            }));
            assert.deepEqual(strokes, [true, true, false]);
        }));

    test('a family with a real bold gets no outline, nor does the sans-serif title of the window', async () => {
        const stroke = locator => locator.evaluate(el => getComputedStyle(el).webkitTextStrokeWidth);
        await withNote({fontFamily: 'sans-serif', notes: HTML}, async (page, shown) => {
            assert.equal(await stroke(shown.locator('b')), '0px');
        });
        await withNote({fontFamily: ONE_WEIGHT, notes: HTML}, async (page, shown) => {
            assert.notEqual(await stroke(shown.locator('b')), '0px');
            const outside = await page.locator('.modal-content').first().evaluate(modal => {
                const b = modal.appendChild(document.createElement('b'));
                return getComputedStyle(b).webkitTextStrokeWidth;
            });
            assert.equal(outside, '0px');
            await shown.click();
            assert.equal(await stroke(page.locator('.pell-button[title="Bold"] b')), '0px');
        });
    });
});
