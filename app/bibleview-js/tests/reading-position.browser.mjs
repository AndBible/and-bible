import assert from 'node:assert/strict';
import {after, before, describe, test} from 'node:test';
import {chromium} from 'playwright';
import {createServer} from 'vite';

// The text stays where it is when the page is laid out for another width (#4458), as when a phone is turned. Needs a real
// layout. Every test runs with the browser's own scroll anchoring and without it, as WebKit (iOS) has none.
// Run: CHROMIUM_PATH=/opt/google/chrome/chrome node --test tests/reading-position.browser.mjs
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

const PORTRAIT = {width: 393, height: 700};
const LANDSCAPE = {width: 852, height: 340};
const LABEL = {id: 'l', name: 'Pad', isRealLabel: true, style: {color: 0, isSpeak: false, isParagraphBreak: false,
    displayStyle: 'HIGHLIGHT', displayStyleWholeVerse: 'HIGHLIGHT', customIcon: null}};

/** A page whose native side answers chapter requests and keeps the reported verses. All tests of a group share it: loading is slow. */
async function openPage(anchoring) {
    const page = await browser.newPage({viewport: PORTRAIT});
    await page.addInitScript(() => {
        window.testReports = [];
        window.testChapter = n => {
            const {direction, words} = window.testBook;
            return {
                id: `chapter-${n}`, type: 'bible', bookInitials: 'KJV', bookAbbreviation: 'KJV', bookName: 'KJV',
                bookCategory: 'BIBLE', bibleBookName: 'John', key: `John.${n}`, osisRef: `John.${n}`, annotateRef: '',
                v11n: 'KJVA', addChapter: true, chapterNumber: n, bookmarks: [], genericBookmarks: [], aiDocMarkers: [],
                ordinalRange: [n * 1000 + 1, n * 1000 + 40], originalOrdinalRange: [n * 1000 + 1, n * 1000 + 40],
                readingProgress: null, isNativeHtml: false, isMyDocument: false, isAiDocument: false,
                osisFragment: {
                    key: `KJV--John.${n}`, keyName: `John ${n}`, bookInitials: 'KJV', bookAbbreviation: 'KJV',
                    osisRef: `John.${n}`, v11n: 'KJVA', bookCategory: 'BIBLE', isNewTestament: true, features: {},
                    ordinalRange: [n * 1000 + 1, n * 1000 + 40], language: direction === 'rtl' ? 'he' : 'en', direction, hasStrongs: false,
                    xml: `<div>${Array.from({length: 40}, (_, i) => `<verse osisID="John.${n}.${i + 1}" verseOrdinal="${n * 1000 + i + 1}">`
                        // Verses of different lengths, so that several begin on some lines.
                        + Array.from({length: words * (1 + i % 3) / 2}, (_, w) => direction === 'rtl' ? 'בראשית' : `word${w}`).join(' ')
                        + '</verse> ').join('')}</div>`,
                },
            };
        };
        window.androidBridge = {
            desktop: true,
            getActiveLanguages: () => '["en"]',
            postMessage(json) {
                const {method, args} = JSON.parse(json);
                const answer = n => setTimeout(() => window.bibleView.response(args[0], window.testChapter(n)), 30);
                if (method === 'scrolledToOrdinal') window.testReports.push(args[1]);
                if (method === 'requestMoreToEnd') answer(++window.testBook.last);
                if (method === 'requestMoreToBeginning') answer(--window.testBook.first);
            },
        };
    });
    await page.goto(`${origin}?lang=en-US`, {timeout: 120000});
    await page.waitForFunction(() => window.bibleView?.emit && window.bibleViewDebug?.documents, null, {timeout: 120000});
    page.setDefaultTimeout(8000);
    if (!anchoring) await page.addStyleTag({content: '* { overflow-anchor: none !important; }'});
    return page;
}

/** Opens chapter 3 at verse 16 (ordinal 3016) in portrait. */
async function openChapter(page, {direction = 'ltr', words = 30, config = {}, offsets = {}} = {}) {
    await page.setViewportSize(PORTRAIT);
    await page.evaluate(({direction, words, config, offsets}) => {
        window.testBook = {direction, words, first: 3, last: 3};
        Object.assign(window.bibleViewDebug.config, {infiniteScroll: false}, config);
        window.bibleView.emit('clear_document');
        window.bibleView.emit('add_documents', window.testChapter(3));
        window.bibleView.emit('setup_content', {topOffset: 0, bottomOffset: 0, ...offsets, jumpToOrdinal: 3016});
    }, {direction, words, config, offsets});
    await page.locator('#o-3016').waitFor();
    await settled(page);
}

/** Waits until the page has not scrolled for a while (or gives up after 3 s). */
const settled = page => page.evaluate(async () => {
    const start = Date.now();
    for (let last = null, since = start; Date.now() - since < 250 && Date.now() - start < 3000;) {
        await new Promise(resolve => requestAnimationFrame(resolve));
        const now = `${window.scrollY} ${document.documentElement.scrollHeight}`;
        if (now !== last) { last = now; since = Date.now(); }
    }
});

async function turn(page, size) {
    await page.setViewportSize(size);
    await page.waitForFunction(width => window.innerWidth === width, size.width);
    await settled(page);
}

const verseTop = (page, ordinal = 3016) => page.evaluate(id => document.getElementById(id).getBoundingClientRect().top, `o-${ordinal}`);

const near = (actual, expected, message, tolerance = 1.5) =>
    assert.ok(Math.abs(actual - expected) <= tolerance, `${message}: ${actual}, expected ${expected}`);

/** Marks a word in the middle of the text and returns where its line is. */
const markWord = (page, ordinal, word) => page.evaluate(({id, word}) => {
    const walker = document.createTreeWalker(document.getElementById(id), NodeFilter.SHOW_TEXT);
    for (let node; (node = walker.nextNode());) {
        const at = node.data.indexOf(`${word} `);
        if (at < 0) continue;
        window.testWord = document.createRange();
        window.testWord.setStart(node, at);
        window.testWord.setEnd(node, at + word.length);
        return window.testWord.getBoundingClientRect().top;
    }
    throw new Error(`no ${word}`);
}, {id: `o-${ordinal}`, word});
const wordTop = page => page.evaluate(() => window.testWord.getBoundingClientRect().top);

for (const anchoring of [true, false]) {
    describe(`a new width, ${anchoring ? 'with' : 'without'} the browser's own scroll anchoring`, () => {
        let page;
        before(async () => { page = await openPage(anchoring); });
        after(() => page?.close());
        const withPage = (options, run) => async () => {
            await openChapter(page, options);
            await run(page);
        };

        test('keeps the verse at the top, turning back and forth', withPage({}, async page => {
            const start = await verseTop(page);
            near(start, 0, 'verse 16 is not at the top at the start', 20);
            const reports = await page.evaluate(() => window.testReports.length);
            for (let i = 0; i < 5; i++) {
                await turn(page, LANDSCAPE);
                near(await verseTop(page), start, `landscape ${i}`);
                await turn(page, PORTRAIT);
                near(await verseTop(page), start, `portrait ${i}`);
            }
            assert.equal(await page.evaluate(() => window.testReports.length), reports, 'the current verse was reported again');
        }));

        test('keeps the verse while a window is resized in many steps', withPage({}, async page => {
            const start = await verseTop(page);
            for (let width = 393; width <= 1200; width += 73) await page.setViewportSize({width, height: 600});
            await settled(page);
            near(await verseTop(page), start, 'after the steps');
        }));

        test('is never painted with the text elsewhere', withPage({}, async page => {
            const start = await verseTop(page);
            await page.evaluate(() => {
                window.testTops = [];
                // After the scripts of the frame: the place that is painted.
                const look = () => {
                    if (!window.testTops) return;
                    const channel = new MessageChannel();
                    channel.port1.onmessage = () => window.testTops?.push(document.getElementById('o-3016').getBoundingClientRect().top);
                    channel.port2.postMessage(0);
                    requestAnimationFrame(look);
                };
                look();
            });
            await turn(page, LANDSCAPE);
            const tops = await page.evaluate(() => { const tops = window.testTops; window.testTops = null; return tops; });
            assert.ok(tops.length > 5, `${tops.length} frames`);
            for (const top of tops) near(top, start, 'a frame');
        }));

        test('keeps the line in the middle of a long verse, without drift', withPage({words: 800}, async page => {
            await page.evaluate(() => {
                const rect = document.getElementById('o-3018').getBoundingClientRect();
                window.scrollBy(0, rect.top + rect.height / 2);
            });
            await settled(page);
            const word = await page.evaluate(() => {
                const range = document.caretRangeFromPoint(20, 14);
                return /\w+ /.exec(range.startContainer.data.slice(range.startOffset).replace(/^\w* /, ''))[0].trim();
            });
            const start = await markWord(page, 3018, word);
            for (let i = 0; i < 4; i++) {
                await turn(page, LANDSCAPE);
                near(await wordTop(page), start, `${word} in landscape ${i}`, 30);
                await turn(page, PORTRAIT);
                near(await wordTop(page), start, `${word} in portrait ${i}`);
            }
        }));

        test('keeps the verse with several chapters loaded before and after it', withPage({config: {infiniteScroll: true}}, async page => {
            await page.evaluate(() => window.scrollTo(0, 0));
            await settled(page);
            await page.evaluate(() => window.scrollTo(0, document.getElementById('bottom').offsetTop - window.innerHeight));
            await settled(page);
            assert.ok(await page.evaluate(() => document.querySelectorAll('.bible-document').length) >= 3);
            await page.evaluate(() => window.bibleView.emit('scroll_to_verse', 'o-3016', {now: true}));
            await settled(page);
            const start = await verseTop(page);
            for (let i = 0; i < 2; i++) {
                await turn(page, LANDSCAPE);
                near(await verseTop(page), start, `landscape ${i}`);
                await turn(page, PORTRAIT);
                near(await verseTop(page), start, `portrait ${i}`);
            }
        }));

        test('shows the verse that is being read aloud when the turn comes in the middle of the scroll to it', withPage({}, async page => {
            const start = await verseTop(page);
            await page.evaluate(() => window.bibleView.emit('scroll_to_verse', 'o-3017', {duration: 600}));
            await page.waitForTimeout(150);
            await turn(page, LANDSCAPE);
            near(await verseTop(page, 3017), start, 'verse 17');
            await turn(page, PORTRAIT);
            near(await verseTop(page, 3017), start, 'verse 17 turned back');
        }));

        test('stays with the reader who is scrolling', withPage({}, async page => {
            await page.evaluate(() => {
                window.testScrolling = setInterval(() => window.scrollBy(0, 6), 16);
            });
            await page.waitForTimeout(700);
            const before = await page.evaluate(() => document.elementFromPoint(40, 40).closest('.ordinal').id.slice(2));
            await page.setViewportSize(LANDSCAPE);
            await page.waitForTimeout(100);
            await page.evaluate(() => clearInterval(window.testScrolling));
            await settled(page);
            const after = await page.evaluate(() => document.elementFromPoint(40, 40).closest('.ordinal').id.slice(2));
            assert.ok(+before > 3016, before);
            assert.ok(Math.abs(after - before) <= 2, `${before} became ${after}`);
        }));

        test('keeps the place that the reader scrolled to after a turn', withPage({}, async page => {
            await turn(page, LANDSCAPE);
            await page.mouse.move(300, 200);
            await page.mouse.wheel(0, 300);
            await settled(page);
            const verse = await page.evaluate(() => {
                const verses = [...document.querySelectorAll('.ordinal')];
                return +verses.find(el => el.getBoundingClientRect().top >= -2).dataset.ordinal;
            });
            const start = await verseTop(page, verse);
            assert.ok(verse > 3016, `${verse}`);
            await turn(page, PORTRAIT);
            await turn(page, LANDSCAPE);
            near(await verseTop(page, verse), start, `verse ${verse}`);
        }));

        for (const offsetsFirst of [true, false]) {
            test(`keeps the verse below the toolbar when its height changes ${offsetsFirst ? 'before' : 'after'} the turn`,
                withPage({offsets: {topOffset: 60}}, async page => {
                    const start = await verseTop(page);
                    for (const [size, top] of [[LANDSCAPE, 20], [PORTRAIT, 60], [LANDSCAPE, 20], [PORTRAIT, 60]]) {
                        const offsets = () => page.evaluate(top => window.bibleView.emit('set_offsets', top, 0, {immediate: true}), top);
                        if (offsetsFirst) await offsets();
                        await turn(page, size);
                        if (!offsetsFirst) await offsets();
                        await settled(page);
                        near(await verseTop(page), start - 60 + top, `${size.width} wide`);
                    }
                }));
        }

        test('keeps the verse written from right to left', withPage({direction: 'rtl'}, async page => {
            const start = await verseTop(page);
            for (const size of [LANDSCAPE, PORTRAIT, LANDSCAPE]) {
                await turn(page, size);
                near(await verseTop(page), start, `${size.width} wide`);
            }
        }));

        test('keeps the verse at the top when turned right after a chapter was added above it',
            withPage({config: {infiniteScroll: true}}, async page => {
                const before = await page.evaluate(() => {
                    window.scrollTo(0, 0);
                    return document.getElementById('o-3001').getBoundingClientRect().top;
                });
                await page.locator('#o-2001').waitFor({state: 'attached'});
                await turn(page, LANDSCAPE);
                near(await verseTop(page, 3001), before, 'landscape', 4);
                await turn(page, PORTRAIT);
                near(await verseTop(page, 3001), before, 'portrait', 4);
            }));

        test('keeps the text of a dictionary entry, turned after a new text size without a scroll', withPage({}, async page => {
            await page.evaluate(() => {
                const xml = `<div>${Array.from({length: 60}, (_, i) => `<div>paragraph${i} ${'some words '.repeat(30)}</div>`).join('')}</div>`;
                const chapter = window.testChapter(3);
                window.bibleViewDebug.documents.splice(0, Infinity, {...chapter, id: 'entry', type: 'osis', bookCategory: 'DICTIONARY',
                    osisFragment: {...chapter.osisFragment, bookCategory: 'DICTIONARY', xml}});
            });
            await page.getByText('paragraph20 ').waitFor();
            await settled(page);
            await page.getByText('paragraph20 ').evaluate(el => window.scrollBy(0, el.getBoundingClientRect().top - 2));
            await settled(page);
            const fontSize = await page.evaluate(() => window.bibleViewDebug.config.fontSize);
            const setFontSize = size => page.evaluate(size => window.bibleView.emit('set_config',
                {config: {fontSize: size}, appSettings: {}, initial: false}), size);
            try {
                await setFontSize(fontSize + 8);
                await settled(page);
                // The larger text moved another line to the top; that one is to stay. Its first character is followed.
                const start = await page.evaluate(() => {
                    const caret = document.caretRangeFromPoint(20, 14);
                    window.testWord = document.createRange();
                    window.testWord.setStart(caret.startContainer, caret.startOffset);
                    window.testWord.setEnd(caret.startContainer, caret.startOffset + 1);
                    return window.testWord.getBoundingClientRect().top;
                });
                for (let i = 0; i < 2; i++) {
                    await turn(page, LANDSCAPE);
                    near(await wordTop(page), start, `landscape ${i}`, 30);
                    await turn(page, PORTRAIT);
                    near(await wordTop(page), start, `portrait ${i}`);
                }
            } finally {
                await setFontSize(fontSize);
            }
        }));

        test('keeps the verse behind the window of a note that is being edited', withPage({}, async page => {
            const start = await verseTop(page);
            await page.evaluate(label => {
                window.bibleView.emit('update_labels', [label]);
                window.bibleView.emit('add_or_update_bookmarks', [{
                    id: 'note', type: 'bookmark', labels: ['l'], primaryLabelId: 'l', bookmarkToLabels: [], hasNote: true, notes: '<div>note</div>',
                    notesContentType: 'HTML', ordinalRange: [3016, 3016], originalOrdinalRange: [3016, 3016],
                    verseRangeAbbreviated: 'John 3:16', verseRangeOnlyNumber: '3:16', osisRef: 'John.3.16', v11n: 'KJVA',
                    text: 'x', fullText: 'x', bookInitials: 'KJV', wholeVerse: true,
                }]);
                window.bibleView.emit('bookmark_clicked', 'note', {openNotes: true});
            }, LABEL);
            await page.locator('.modal-content .notes-display').click();
            await page.locator('.modal-content .pell-content').waitFor();
            await settled(page);
            for (const size of [LANDSCAPE, PORTRAIT]) {
                await turn(page, size);
                near(await verseTop(page), start, `${size.width} wide`);
            }
        }));

        test('keeps the text of a StudyPad, and the editor open in it', withPage({}, async page => {
            await page.evaluate(label => {
                window.bibleView.emit('update_labels', [label]);
                window.bibleViewDebug.documents.splice(0, Infinity, {id: 'd', type: 'journal', label, bookmarks: [],
                    genericBookmarks: [], bookmarkToLabels: [], genericBookmarkToLabels: [],
                    journalTextEntries: Array.from({length: 20}, (_, i) => ({id: `e${i}`, type: 'journal', labelId: 'l',
                        contentType: 'HTML', orderNumber: i, indentLevel: 0, text: `<div>entry ${i} ${'some words '.repeat(25)}</div>`}))});
            }, LABEL);
            await page.locator('.notes-display').first().waitFor();
            await settled(page);
            const entry = page.locator('.notes-display', {hasText: 'entry 9 '});
            await entry.evaluate(el => window.scrollBy(0, el.getBoundingClientRect().top - 2));
            await settled(page);
            const top = locator => locator.evaluate(el => el.getBoundingClientRect().top);
            const start = await top(entry);
            for (const size of [LANDSCAPE, PORTRAIT]) {
                await turn(page, size);
                near(await top(entry), start, `${size.width} wide`, 4);
            }
            await page.locator('.notes-display', {hasText: 'entry 10 '}).click();
            const editor = page.locator('.pell-content');
            await editor.waitFor();
            await settled(page);
            await turn(page, LANDSCAPE);
            const box = await editor.boundingBox();
            assert.ok(box.y < LANDSCAPE.height && box.y + box.height > 0, `the editor left the view: ${JSON.stringify(box)}`);
        }));
    });
}
