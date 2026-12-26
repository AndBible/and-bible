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
const ONE_WEIGHT_FAMILIES = [ONE_WEIGHT, 'sans-serif-thin', 'sans-serif-black', 'sans-serif-condensed-medium'];
const FACE = ONE_WEIGHT_FAMILIES.map(family => `@font-face { font-family: "${family}"; font-weight: 100 900;
    src: local("DejaVu Sans"), local("Liberation Sans"), local("Noto Sans"), local("Arial"); }`).join('\n');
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

/** Opens a page in [fontFamily] with [notes] in the bookmark's window ('modal'), in My Notes ('myNotes') or as a text of a StudyPad ('studyPad'). */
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
            } else if (place === 'studyPad') {
                const label = {id: 'l', name: 'Pad', isRealLabel: true, style: {color: 0, isSpeak: false, isParagraphBreak: false,
                    displayStyle: 'HIGHLIGHT', displayStyleWholeVerse: 'HIGHLIGHT', customIcon: null}};
                window.bibleView.emit('update_labels', [label]);
                documents.splice(0, Infinity, {id: 'd', type: 'journal', label, bookmarks: [], genericBookmarks: [],
                    bookmarkToLabels: [], genericBookmarkToLabels: [],
                    journalTextEntries: [{id: 'e', type: 'journal', labelId: 'l', text: notes, contentType: format, orderNumber: 0, indentLevel: 0}]});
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

/** What the native side is asked to save when [edit] has run in the editor of [options.place]. */
async function savedAfter(options, edit) {
    let result;
    await withNote({place: 'myNotes', ...options}, async (page, shown) => {
        await shown.click();
        const editor = page.locator('.pell-content');
        await editor.waitFor();
        await edit(page, editor);
        const caret = await editor.evaluate(el => {
            const range = document.createRange();
            range.selectNodeContents(el);
            range.setEnd(getSelection().focusNode, getSelection().focusOffset);
            return range.toString().length;
        });
        await page.locator('.pell-button.end').click();
        const saved = await page.evaluate(() => window.calls.filter(c => c[0] === 'saveBookmarkNote').at(-1)[2]);
        result = {saved, caret};
    });
    return result;
}

/** Selects from offset [from] of the text node that starts with [start] to offset [to] of the one that starts with [end]. */
const select = (editor, start, from, end = start, to = from) => editor.evaluate((el, [start, from, end, to]) => {
    const walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT);
    const nodes = [];
    while (walker.nextNode()) nodes.push(walker.currentNode);
    const node = text => nodes.find(node => node.data.startsWith(text));
    getSelection().setBaseAndExtent(node(start), from, node(end), to);
}, [start, from, end, to]);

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

describe('bold in a font family of one weight', {concurrency: 4}, () => {
    test('the test font draws bold with the glyphs of normal text', () => withNote({fontFamily: ONE_WEIGHT, notes: HTML}, async (page, shown) => {
        await page.addStyleTag({content: 'b { -webkit-text-stroke-width: 0 !important; text-shadow: none !important }'});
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
            const effects = await page.evaluate(() => ['<h3>x</h3>', '<span class="hi-bold">x</span>', '<i>x</i>', '<span class="read-count">x</span>', '<span class="type-buffer">x</span>', '<b style="font-weight: normal">x</b>', '<b style="FONT-WEIGHT: 400">x</b>'].map(html => {
                const host = document.querySelector('#content').appendChild(document.createElement('div'));
                host.innerHTML = html;
                return getComputedStyle(host.firstChild).textShadow !== 'none';
            }));
            assert.deepEqual(effects, [true, true, false, true, true, false, false]);
        }));

    test('a family with a real bold gets no effect, nor does the sans-serif title of the window', async () => {
        const shadow = locator => locator.evaluate(el => getComputedStyle(el).textShadow);
        await withNote({fontFamily: 'sans-serif', notes: HTML}, async (page, shown) => {
            assert.equal(await shadow(shown.locator('b')), 'none');
        });
        await withNote({fontFamily: ONE_WEIGHT, notes: HTML}, async (page, shown) => {
            assert.notEqual(await shadow(shown.locator('b')), 'none');
            const outside = await page.locator('.modal-content').first().evaluate(modal => {
                const b = modal.appendChild(document.createElement('b'));
                return getComputedStyle(b).textShadow;
            });
            assert.equal(outside, 'none');
            await shown.click();
            assert.equal(await shadow(page.locator('.pell-button[title="Bold"] b')), 'none');
        });
    });

    // Chromium's editor writes some styles of a stylesheet into the note's HTML when it joins, splits or replaces text.
    // The same edits in a font with a real bold, where there is no effect, tell what the note should be.
    const EDITS = {
        'Backspace joins a heading to the line above': ['<div>aaa</div><h1>bbb</h1>', async (page, editor) => {
            await select(editor, 'bbb', 0);
            await page.keyboard.press('Backspace');
        }],
        'Delete joins a line to a heading': ['<h1>aaa</h1><div>bbb</div>', async (page, editor) => {
            await select(editor, 'aaa', 3);
            await page.keyboard.press('Delete');
        }],
        'joining a line with a bold word to a heading': ['<h2>aaa</h2><div><b>bbb</b> ccc</div>', async (page, editor) => {
            await select(editor, 'bbb', 0);
            await page.keyboard.press('Backspace');
        }],
        'typing over text from a line into a heading': ['<div>aaa</div><h1>bbb ccc</h1>', async (page, editor) => {
            await select(editor, 'aaa', 1, 'bbb', 2);
            await page.keyboard.type('zz');
        }],
        'typing over text that ends in bold': ['<div>aaa <b>bbb</b> ccc</div><div><b>ddd</b> eee</div>', async (page, editor) => {
            await select(editor, 'bbb', 1, 'ddd', 2);
            await page.keyboard.type('zz');
        }],
        'splitting a heading and joining it again': ['<div>aaa</div><h1>bbb ccc</h1>', async (page, editor) => {
            await select(editor, 'bbb', 4);
            await page.keyboard.press('Enter');
            await page.keyboard.press('Backspace');
            await select(editor, 'bbb', 0);
            await page.keyboard.press('Backspace');
        }],
        'undo and redo of a join': ['<div>aaa</div><h1>bbb</h1>', async (page, editor) => {
            await select(editor, 'bbb', 0);
            for (const key of ['Backspace', 'Control+z', 'Control+Shift+z']) await page.keyboard.press(key);
            await page.keyboard.type('x');
        }],
        'copying and pasting a heading': ['<div>aaa</div><h1>bbb</h1>', async (page, editor) => {
            await select(editor, 'bbb', 0, 'bbb', 3);
            await page.keyboard.press('Control+c');
            await select(editor, 'aaa', 1);
            await page.keyboard.press('Control+v');
        }],
        'editing around styles that the note already has': [
            '<div>aaa</div><h1><span style="text-shadow: red 1px 1px 2px; -webkit-text-stroke-width: 1px;">bbb</span> ccc</h1>', async (page, editor) => {
                await select(editor, 'bbb', 0);
                await page.keyboard.press('Backspace');
            }],
    };
    for (const [name, [notes, edit]] of Object.entries(EDITS)) {
        test(`leaves no trace in the saved note: ${name}`, async () => {
            const [expected, actual] = await Promise.all(['sans-serif', ONE_WEIGHT].map(fontFamily => savedAfter({fontFamily, notes}, edit)));
            assert.deepEqual(actual, expected);
            assert.notEqual(actual.saved, notes);
            // Something that both fonts save would not differ.
            if (!/shadow|stroke/.test(notes)) assert.doesNotMatch(actual.saved, /shadow|stroke/);
        });
    }

    // The editor joins lines by moving text, and Chromium then writes the look of the surroundings onto the moved text (#4381).
    const JOINS = {
        'Backspace at the start of a heading': ['<div>aaa</div><h1>bbb</h1>', 'bbb', 0, 'Backspace', '<div>aaabbb</div>'],
        'Delete at the end of a heading': ['<h1>aaa</h1><div>bbb</div>', 'aaa', 3, 'Delete', '<h1>aaabbb</h1>'],
        'keeps bold, italic, underline and links': [
            '<h2>aaa</h2><div><b>bbb</b> <i>ccc</i> <u>ddd</u> <a href="osis://?osis=Gen.1">eee</a></div>', 'bbb', 0, 'Backspace',
            '<h2>aaa<b>bbb</b> <i>ccc</i> <u>ddd</u> <a href="osis://?osis=Gen.1">eee</a></h2>'],
        'Backspace at the start of the first list item': ['<div>aaa</div><ul><li>bbb</li><li>ccc</li></ul>', 'bbb', 0, 'Backspace',
            '<div>aaabbb</div><ul><li>ccc</li></ul>'],
        'Delete at the end of the line before a list': ['<div>aaa</div><ul><li><b>bbb</b></li></ul>', 'aaa', 3, 'Delete', '<div>aaa<b>bbb</b></div>'],
        'Backspace between list items': ['<ol><li>aaa</li><li><i>bbb</i></li></ol>', 'bbb', 0, 'Backspace', '<ol><li>aaa<i>bbb</i></li></ol>'],
        'Backspace after an indented block': [
            '<blockquote style="margin: 0 0 0 40px; border: none; padding: 0px;"><div>aaa</div></blockquote><div>bbb</div>', 'bbb', 0, 'Backspace',
            '<blockquote style="margin: 0 0 0 40px; border: none; padding: 0px;"><div>aaabbb</div></blockquote>'],
        'keeps colours and fonts that the note already had': [
            '<div>aaa</div><h1><span style="color: red; font-size: 20px;">bbb</span> <span style="font-family: serif; background-color: yellow;">ccc</span></h1>',
            'bbb', 0, 'Backspace',
            '<div>aaa<span style="color: red; font-size: 20px;">bbb</span> <span style="font-family: serif; background-color: yellow;">ccc</span></div>'],
        // Saved by an earlier version: left as it is.
        'does not clean up what was saved before': [
            '<div>aaa <span style="font-size: var(--font-size);">zzz</span></div><h1>bbb</h1>', 'bbb', 0, 'Backspace',
            '<div>aaa <span style="font-size: var(--font-size);">zzz</span><span style="font-size: var(--font-size);">bbb</span></div>'],
    };
    for (const [name, [notes, start, offset, key, expected]] of Object.entries(JOINS)) {
        for (const [themeName, theme] of [['light', THEMES.light], ['dark', THEMES.dark]]) {
            test(`joining lines saves no look of the editor, ${themeName}: ${name}`, async () => {
                const {saved} = await savedAfter({fontFamily: 'sans-serif', notes, theme}, async (page, editor) => {
                    await select(editor, start, offset);
                    await page.keyboard.press(key);
                });
                assert.equal(saved, expected);
            });
        }
    }

    test('joining lines saves no look of the editor after undo, redo and more typing', async () => {
        const {saved, caret} = await savedAfter({fontFamily: 'sans-serif', notes: '<div>aaa</div><h1>bbb</h1>'}, async (page, editor) => {
            await select(editor, 'bbb', 0);
            for (const key of ['Backspace', 'Control+z', 'Control+Shift+z']) await page.keyboard.press(key);
            await page.keyboard.type('x');
        });
        assert.equal(saved, '<div>aaaxbbb</div>');
        assert.equal(caret, 4);
    });

    test('joining lines saves no look of the editor when the theme changes while it is open', async () => {
        const {saved} = await savedAfter({fontFamily: 'sans-serif', notes: '<div>aaa</div><h1>bbb</h1>'}, async (page, editor) => {
            await select(editor, 'bbb', 0);
            await page.keyboard.press('Backspace');
            const color = await editor.evaluate(el => getComputedStyle(el).color);
            await page.evaluate(() => { window.bibleViewDebug.appSettings.nightMode = true; });
            await page.waitForFunction(color => getComputedStyle(document.querySelector('.pell-content')).color !== color, color);
            await page.keyboard.type('z');
        });
        assert.equal(saved, '<div>aaazbbb</div>');
    });

    test('B in a heading makes the selected word visibly normal, and typing in it too', () =>
        withNote({fontFamily: ONE_WEIGHT, notes: `<h1>${WORD}</h1><h1>${WORD}</h1>`, place: 'myNotes'}, async (page, shown) => {
            await shown.click();
            const editor = page.locator('.pell-content');
            await editor.evaluate(el => getSelection().selectAllChildren(el.firstChild));
            await page.locator('.pell-button[title="Bold"]').click();
            await editor.evaluate(el => {
                getSelection().collapse(el, 0);
                const text = el.lastChild.firstChild;
                text.replaceWith(Object.assign(document.createElement('i'), {style: 'font-style: normal', textContent: text.data}));
            });
            await assertBoldVisible(page, editor.locator('h1 > span'), editor.locator('h1 > i'));
            await select(editor, WORD, 3);
            await page.keyboard.type('x');
            assert.equal(await editor.locator('h1 > span').evaluate(el => getComputedStyle(el).textShadow), 'none');
        }));

    test('a shadow that the note has of its own is drawn as before in a family with a real bold', () => {
        const notes = '<div style="text-shadow: red 2px 2px 2px">a <b>b</b> <span style="font-weight: normal">c</span></div>';
        return withNote({fontFamily: 'sans-serif', notes}, async (page, shown) => {
            const shadows = await shown.locator('b, span').evaluateAll(els => els.map(el => getComputedStyle(el).textShadow));
            assert.deepEqual(shadows, Array(2).fill('rgb(255, 0, 0) 2px 2px 2px'));
        });
    });

    test('a font that was removed leaves no effect behind', () => withNote({fontFamily: ONE_WEIGHT, notes: HTML}, async (page, shown) => {
        await assertBoldVisible(page, shown.locator('span'), shown.locator('b'));
        await page.evaluate(() => {
            [...document.querySelectorAll('style')].find(el => el.textContent.includes('sans-serif-condensed-medium')).remove();
            window.bibleView.emit('reload_addons', {fontModuleNames: [], featureModuleNames: [], styleModuleNames: []});
        });
        await page.waitForFunction(() => getComputedStyle(document.querySelector('.modal-content .notes-display b')).textShadow === 'none', null, {timeout: 5000});
    }));

    test('an add-on font that set_config removed leaves no effect behind', () => withNote({fontFamily: ONE_WEIGHT, notes: HTML}, async (page, shown) => {
        // The face moves into the style sheet of an add-on, which the host then takes off its list.
        await page.route('**/fonts/OneWeight/fonts.css', route => route.fulfill({contentType: 'text/css', body: FACE}));
        const shadow = value => page.waitForFunction(value => (getComputedStyle(document.querySelector('.modal-content .notes-display b')).textShadow === 'none') === value,
            value, {timeout: 5000});
        await page.evaluate(() => window.bibleView.emit('set_config', {config: {}, appSettings: {fontModuleNames: ['OneWeight']}}));
        await page.waitForFunction(() => document.querySelector('link[href="/fonts/OneWeight/fonts.css"]')?.sheet);
        await page.evaluate(() => [...document.querySelectorAll('style')].find(el => el.textContent.includes('sans-serif-condensed-medium')).remove());
        await shadow(false);
        await assertBoldVisible(page, shown.locator('span'), shown.locator('b'));
        await page.evaluate(() => window.bibleView.emit('set_config', {config: {}, appSettings: {fontModuleNames: []}}));
        await shadow(true);
    }));

    // Every kind of edit that the editor offers, in an order that only the session's number decides.
    const SESSIONS = 150;
    for (const [i, family] of ONE_WEIGHT_FAMILIES.entries()) {
        const place = ['modal', 'myNotes', 'studyPad'][i % 3];
        test(`random edits save the same note as with a real bold: ${family}, ${place}`, async () => {
            const [expected, actual] = await Promise.all(['sans-serif', family].map(async fontFamily => {
                let result;
                await withNote({fontFamily, notes: HTML, place}, async (page, shown) => {
                    await shown.click();
                    await page.locator('.pell-content').waitFor();
                    result = await page.evaluate(randomSessions, [i * SESSIONS, SESSIONS]);
                });
                return result;
            }));
            const changed = actual.saved.findIndex((html, i) => html !== expected.saved[i]);
            assert.equal(actual.saved[changed], expected.saved[changed], `session ${changed}`);
            assert.deepEqual(actual.saved.filter(html => /shadow|stroke/.test(html)), []);
            assert.ok(new Set(actual.saved).size > SESSIONS / 2, 'the sessions differ from each other');
            // The effect is on the bold text, all of it, and on nothing else.
            assert.deepEqual(actual.wrongEffect, []);
            assert.ok(actual.boldTexts > SESSIONS / 2, `${actual.boldTexts} bold texts`);
        });
    }
});

/** Runs in the page: [count] editing sessions from number [first] on, each in an editor of its own beside the open one. */
async function randomSessions([first, count]) {
    const {init} = await import('/src/lib/pell/pell.js');
    const NOTES = [
        '<div>aaa bbb</div><h1>ccc ddd</h1><div>eee <b>fff ggg</b> hhh</div>',
        '<h2>one <span style="font-weight: normal;">two</span></h2><ul><li>x <b>y</b></li><li>z</li></ul>',
        'plain <b>bold <i>both</i></b> end',
        '<div><b>aa</b></div><blockquote>q <strong>s</strong></blockquote><div><span style="font-weight:bold">b</span><br></div>',
    ];
    const EDITS = [
        ['delete'], ['delete'], ['forwardDelete'], ['insertText', 'zz'], ['insertText', 'q'], ['insertParagraph'],
        ['bold'], ['bold'], ['italic'], ['underline'], ['formatBlock', '<h1>'], ['formatBlock', '<div>'],
        ['insertOrderedList'], ['insertUnorderedList'], ['indent'], ['outdent'], ['undo'], ['redo'],
        ['createLink', 'osis://?osis=Gen.1'], ['insertHTML', '<a href="osis://?osis=Gen.2">Gen 2</a>'], ['paste'], ['drop'],
    ];
    const saved = [];
    const wrongEffect = [];
    let boldTexts = 0;
    const container = document.querySelector('.html-editor');
    for (let session = first; session < first + count; session++) {
        let state = session + 1;
        const random = n => {
            state = Math.imul(state ^ state >>> 15, 2246822519) + 0x9e3779b9 >>> 0;
            return (state >>> 8) % n;
        };
        const host = container.appendChild(document.createElement('div'));
        let html = NOTES[session % NOTES.length];
        const {content} = init({element: host, onChange: changed => { html = changed; }, actions: ['bold']});
        content.innerHTML = html;
        content.focus();
        const texts = () => {
            const walker = document.createTreeWalker(content, NodeFilter.SHOW_TEXT);
            const nodes = [];
            while (walker.nextNode()) nodes.push(walker.currentNode);
            return nodes;
        };
        // The undo history belongs to the page; do not go back into the previous session.
        let undoable = 0;
        for (let step = 0; step < 14; step++) {
            const nodes = texts();
            if (nodes.length && random(3)) {
                const place = () => {
                    const node = nodes[random(nodes.length)];
                    return [node, [0, node.length, random(node.length + 1)][random(3)]];
                };
                const start = place();
                if (random(2)) getSelection().collapse(...start);
                else getSelection().setBaseAndExtent(...start, ...place());
            }
            const [command, value] = EDITS[random(EDITS.length)];
            if (command === 'undo') {
                if (!undoable) continue;
                undoable--;
            } else undoable++;
            if (command === 'paste' || command === 'drop') {
                const data = new DataTransfer();
                data.setData('text/plain', 'p1\np2');
                data.setData('text/html', '<h1>p1</h1><b>p2</b>');
                content.dispatchEvent(command === 'paste'
                    ? new ClipboardEvent('paste', {clipboardData: data, bubbles: true, cancelable: true})
                    : new DragEvent('drop', {dataTransfer: data, bubbles: true, cancelable: true}));
            } else document.execCommand(command, false, value);
        }
        saved.push(html);
        for (const node of texts().filter(node => node.data.trim())) {
            const style = getComputedStyle(node.parentElement);
            const bold = style.fontWeight >= 600;
            if (bold) boldTexts++;
            if (bold !== (style.textShadow !== 'none' || parseFloat(style.webkitTextStrokeWidth) > 0)) wrongEffect.push([session, node.data, html]);
        }
        host.remove();
    }
    return {saved, wrongEffect: wrongEffect.slice(0, 3), boldTexts};
}
