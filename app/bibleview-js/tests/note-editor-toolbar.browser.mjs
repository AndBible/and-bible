import assert from 'node:assert/strict';
import {after, before, describe, test} from 'node:test';
import {chromium} from 'playwright';
import {createServer} from 'vite';

// jsdom has neither focus changes by a press, nor execCommand, nor layout: run the real page in Chromium.
// Run: CHROMIUM_PATH=/opt/google/chrome/chrome node --test tests/note-editor-toolbar.browser.mjs
let server;
let browser;
let context;
let origin;
before(async () => {
    server = await createServer({define: {'process.env.NODE_ENV': JSON.stringify('debug')}, server: {port: 0}});
    await server.listen();
    origin = server.resolvedUrls.local[0];
    browser = await chromium.launch({executablePath: process.env.CHROMIUM_PATH, headless: true, args: ['--no-sandbox']});
    // Vite transforms every module on the first load; do it once, outside the tests' own timeouts.
    // The tests share the context, and so its cache.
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

const FIELD = {HTML: '.pell-content', MARKDOWN: 'textarea.md-content'};
const FORMATS = Object.keys(FIELD);

const note = (format, notes) => ({
    id: 'note', type: 'bookmark', labels: [], bookmarkToLabels: [], hasNote: true, notes, notesContentType: format,
    ordinalRange: [1, 1], originalOrdinalRange: [1, 1], verseRangeAbbreviated: 'Luke 1:46', verseRangeOnlyNumber: '1:46',
    osisRef: 'Luke.1.46', v11n: 'KJVA', text: 'My soul magnifies the Lord', fullText: 'My soul magnifies the Lord',
    bookInitials: 'KJV', wholeVerse: true,
});

/** Opens the page with a recording native bridge (`window.calls`), the note's modal or [place] open for editing. */
async function withEditor(format, run, {notes = 'one', place = 'modal'} = {}) {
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
        await page.evaluate(([bookmark, place]) => {
            // An active window with text behind the note: taps outside the note reach the document.
            window.bibleView.emit('set_active', {hasActiveIndicator: false, isActive: true});
            document.querySelector('#content').style.minHeight = '2000px';
            const {documents} = window.bibleViewDebug;
            if (place === 'myNotes') {
                documents.splice(0, Infinity, {id: 'd', type: 'notes', bookmarks: [bookmark], verseRange: 'Luke 1', ordinalRange: [1, 80]});
            } else if (place === 'studyPad') {
                const label = {id: 'l', name: 'Pad', isRealLabel: true, style: {color: 0, isSpeak: false, isParagraphBreak: false,
                    displayStyle: 'HIGHLIGHT', displayStyleWholeVerse: 'HIGHLIGHT', customIcon: null}};
                window.bibleView.emit('update_labels', [label]);
                documents.splice(0, Infinity, {id: 'd', type: 'journal', label, bookmarks: [], genericBookmarks: [],
                    bookmarkToLabels: [], genericBookmarkToLabels: [],
                    journalTextEntries: [{id: 'e', type: 'journal', labelId: 'l', text: bookmark.notes, contentType: bookmark.notesContentType,
                        orderNumber: 0, indentLevel: 2}]});
            } else {
                window.bibleView.emit('add_or_update_bookmarks', [bookmark]);
                window.bibleView.emit('bookmark_clicked', bookmark.id, {openNotes: true});
            }
        }, [note(format, notes), place]);
        const shown = page.locator(place === 'modal' ? '.modal-content .notes-display' : '.notes-display').first();
        await shown.waitFor();
        await shown.click();
        const field = page.locator(FIELD[format]);
        await field.waitFor();
        // The note is put back in its place a few frames after the editor made it higher: measure nothing before that.
        await page.evaluate(async () => {
            const top = () => document.querySelector('.pell-actionbar').getBoundingClientRect().top;
            for (let last = top(), still = 0; still < 10;) {
                await new Promise(resolve => requestAnimationFrame(resolve));
                still = top() === last ? still + 1 : 0;
                last = top();
            }
        });
        await page.evaluate(selector => {
            window.focusLosses = 0;
            document.querySelector(selector).addEventListener('blur', () => window.focusLosses++);
        }, FIELD[format]);
        await run(page, field);
    } finally {
        await page.close();
    }
}

/** Shows a bottom bar of 48 px, with the lower edge of the toolbar [gap] px above it when the page is [height] px high. */
async function aboveBottomBar(page, gap, height) {
    await page.evaluate(() => window.bibleView.emit('set_config',
        {config: {}, appSettings: {isBottomWindow: true, bottomOffset: 48, disableAnimations: true}, initial: true}));
    await page.waitForTimeout(300);
    const actual = await page.evaluate(([gap, height]) => {
        document.querySelector('#content').style.paddingTop = '700px';
        const space = () => height - 48 - document.querySelector('.pell-actionbar').getBoundingClientRect().bottom;
        window.scrollBy({top: gap - space(), behavior: 'instant'});
        return space();
    }, [gap, height]);
    assert.ok(Math.abs(actual - gap) <= 1, `the toolbar is ${actual} px above the bar`);
}

const focusLosses = page => page.evaluate(() => window.focusLosses);
/** Longer than the pause within which two taps are a double click, which does not close the note. */
const DOUBLE_TAP = 500;
const savedNotes = page => page.evaluate(() => window.calls.filter(c => c[0] === 'saveBookmarkNote').map(c => c[2]));
/** Every saved text as [id, text], of a note or a StudyPad entry. */
const savedTexts = page => page.evaluate(() =>
    window.calls.filter(c => ['saveBookmarkNote', 'updateStudyPadTextEntryText'].includes(c[0])).map(c => c.slice(1)));
const text = (format, field) => format === 'HTML' ? field.innerText() : field.inputValue();

/** Points to press on the toolbar: every element of it, and the empty area beside them. */
const toolbarPoints = page => page.evaluate(() => {
    const bar = document.querySelector('.pell-actionbar');
    const {left, right, top, height} = bar.getBoundingClientRect();
    const center = el => { const r = el.getBoundingClientRect(); return [r.left + r.width / 2, r.top + r.height / 2]; };
    const buttons = [...bar.querySelectorAll('.pell-button:not(.end)')];
    // The Bible link opens its own dialog and is not a formatting button.
    const bible = buttons.filter(b => b.querySelector('[data-icon="book-bible"], [data-icon="bible"]'));
    const gaps = [];
    for (let x = left + 1; x < right; x += 2) {
        if (document.elementFromPoint(x, top + height / 2) === bar) gaps.push([x, top + height / 2]);
    }
    // The strip above the buttons, where the "saved" icon can lie on top of the bar.
    const strip = [];
    for (let x = left + 1; x < right; x += 6) strip.push([x, top + 3], [x, top + 12]);
    return {
        strip,
        bible: bible.length,
        buttons: buttons.filter(b => !bible.includes(b)).map(center),
        dividers: [...bar.querySelectorAll('.pell-divider')].map(center),
        gaps: gaps.filter((_, i) => i % 5 === 0),
    };
});

describe('note editor toolbar', {concurrency: 3}, () => {
    for (const format of FORMATS) {
        test(`${format}: no press on the toolbar takes the focus from the text (#4367)`, () => withEditor(format, async (page, field) => {
            const points = await toolbarPoints(page);
            assert.equal(points.bible, 1);
            assert.ok(points.buttons.length >= 7 && points.dividers.length >= 2 && points.gaps.length >= 1, JSON.stringify(points));
            for (const kind of ['strip', 'gaps', 'dividers', 'buttons']) {
                for (const [x, y] of points[kind]) {
                    // Chromium moves a touch between buttons to the nearest one; the mouse presses exactly here.
                    await (kind === 'buttons' ? page.touchscreen.tap(x, y) : page.mouse.click(x, y));
                    assert.equal(await focusLosses(page), 0, `${kind} at ${x},${y}`);
                }
            }
            assert.equal(await field.evaluate(el => el === document.activeElement), true);
        }));

        test(`${format}: tap outside first ends editing with the text saved, the next one closes the note (#4367)`, () => withEditor(format, async (page, field) => {
            await page.keyboard.press('End');
            await page.keyboard.type(' typed');
            await page.touchscreen.tap(180, 600);
            await field.waitFor({state: 'detached', timeout: 5000});
            assert.equal(await page.locator('.modal-content').count(), 1, 'the note stays open');
            assert.match(await page.locator('.modal-content .notes-display').innerText(), /one typed/);
            assert.match((await savedNotes(page)).at(-1), /one typed/);
            await page.waitForTimeout(DOUBLE_TAP);
            await page.touchscreen.tap(180, 600);
            await page.locator('.modal-content').waitFor({state: 'detached', timeout: 5000});
        }));

        test(`${format}: a mouse selection that ends outside the note keeps the editor open`, () => withEditor(format, async (page, field) => {
            const box = await field.boundingBox();
            await page.mouse.move(box.x + 40, box.y + 12);
            await page.mouse.down();
            await page.mouse.move(box.x + 5, 600, {steps: 4});
            await page.mouse.up();
            await page.waitForTimeout(500);
            assert.equal(await field.count(), 1);
        }));

        test(`${format}: closing the note does not write an older text over the last edit`, () => withEditor(format, async (page, field) => {
            await page.keyboard.press('End');
            await page.keyboard.type(' typed');
            // Native has only echoed an earlier save when the note is closed.
            await page.evaluate(b => window.bibleView.emit('add_or_update_bookmarks', [b]), note(format, 'one ty'));
            await page.touchscreen.tap(180, 600);
            await field.waitFor({state: 'detached', timeout: 5000});
            await page.waitForTimeout(DOUBLE_TAP);
            await page.touchscreen.tap(180, 600);
            await page.locator('.modal-content').waitFor({state: 'detached', timeout: 5000});
            assert.match((await savedNotes(page)).at(-1), /one typed/);
        }));

        for (const place of ['modal', 'myNotes', 'studyPad']) {
            for (const width of [339, 411]) {
                test(`${format} ${place}: a tap just below a button does not interrupt the writing at ${width}px (#4398)`, () => withEditor(format, async (page, field) => {
                    // As on a phone with the keyboard open: no bar below the text, and the toolbar near the lower edge, where
                    // the page has a touch blocker while nothing is edited.
                    await page.evaluate(() => window.bibleView.emit('set_config',
                        {config: {}, appSettings: {isBottomWindow: true, bottomOffset: 0}, initial: true}));
                    await page.setViewportSize({width, height: 640});
                    await page.waitForTimeout(300);
                    if (place !== 'modal') {
                        await page.evaluate(() => {
                            document.querySelector('#content').style.paddingTop = '700px';
                            window.scrollBy(0, document.querySelector('.pell-actionbar').getBoundingClientRect().bottom + 20 - window.innerHeight);
                        });
                    }
                    const bar = await page.locator('.pell-actionbar').boundingBox();
                    const space = page.viewportSize().height - bar.y - bar.height;
                    assert.ok(space >= 12 && space < 38, `the toolbar is where the touch blocker would be: ${space}`);
                    await page.keyboard.press('End');
                    await page.keyboard.type(' typed');
                    await page.keyboard.press('Shift+ArrowLeft');
                    // The mouse presses exactly here. Chromium moves a touch to a button within the finger's radius.
                    const cdp = await page.context().newCDPSession(page);
                    const state = () => page.evaluate(selector => {
                        const el = document.querySelector(selector);
                        const {anchorOffset, focusOffset} = window.getSelection();
                        return el && {
                            text: el.value ?? el.innerHTML,
                            selection: el.value === undefined ? [anchorOffset, focusOffset] : [el.selectionStart, el.selectionEnd],
                            focused: el === document.activeElement,
                            focusLosses: window.focusLosses,
                            scrollY: window.scrollY,
                            menus: document.querySelectorAll('.md-popup-menu').length,
                            dialogs: document.querySelectorAll('.modal-content').length,
                        };
                    }, FIELD[format]);
                    const before = await state();
                    const count = await page.locator('.pell-actionbar .pell-button').count();
                    for (let i = 0; i < count; i++) for (const below of [2, 6, 10]) for (const radius of [0, 1, 8]) {
                        const box = await page.locator('.pell-actionbar .pell-button').nth(i).boundingBox();
                        const x = box.x + box.width / 2, y = box.y + box.height + below;
                        if (radius === 0) {
                            await page.mouse.click(x, y);
                        } else {
                            await cdp.send('Input.dispatchTouchEvent', {type: 'touchStart', touchPoints: [{x, y, radiusX: radius, radiusY: radius}]});
                            await cdp.send('Input.dispatchTouchEvent', {type: 'touchEnd', touchPoints: []});
                        }
                        await page.waitForTimeout(50);
                        assert.deepEqual(await state(), before, `button ${i}, ${below} px below, radius ${radius}`);
                    }
                    assert.equal(await field.count(), 1);
                }, {place}));
            }

            for (const width of [339]) {
                test(`${format} ${place}: a finger anywhere on a toolbar button presses that button at ${width}px (#4416)`, () => withEditor(format, async page => {
                    // As on a phone with the keyboard open: the toolbar ends about 25 px above the end of the page, within the 1 cm
                    // of the touch blocker, which lies on top of the page while nothing is edited.
                    await page.evaluate(() => window.bibleView.emit('set_config',
                        {config: {}, appSettings: {isBottomWindow: true, bottomOffset: 0}, initial: true}));
                    await page.setViewportSize({width, height: 640});
                    await page.waitForTimeout(300);
                    await page.evaluate(place => {
                        if (place !== 'modal') {
                            document.querySelector('#content').style.paddingTop = '700px';
                            window.scrollBy(0, document.querySelector('.pell-actionbar').getBoundingClientRect().bottom + 25 - window.innerHeight);
                        }
                        // Clickable text right below and behind the toolbar, to which Chromium could move an uneven touch.
                        const text = document.createElement('div');
                        text.textContent = 'verse text '.repeat(200);
                        text.style.cssText = 'position: absolute; left: 0; right: 0; line-height: 26px; z-index: -1';
                        text.style.top = `${window.scrollY + document.querySelector('.pell-actionbar').getBoundingClientRect().bottom - 60}px`;
                        text.addEventListener('click', () => {});
                        document.querySelector('#content').append(text);
                        // Only the target matters here: the click itself must not change the toolbar.
                        window.addEventListener('click', event => {
                            window.clicked.push([...document.querySelectorAll('.pell-actionbar .pell-button')].indexOf(event.target.closest('.pell-button')));
                            event.preventDefault();
                            event.stopImmediatePropagation();
                        }, true);
                    }, place);
                    const {bottom} = await page.locator('.pell-actionbar').evaluate(el => ({bottom: window.innerHeight - el.getBoundingClientRect().bottom}));
                    assert.ok(bottom >= 12 && bottom < 38, `the toolbar is where the touch blocker would be: ${bottom}`);
                    const cdp = await page.context().newCDPSession(page);
                    const buttons = page.locator('.pell-actionbar .pell-button');
                    const wrong = [];
                    for (let i = 0; i < await buttons.count(); i++) {
                        // A disabled button (undo, redo) leaves the press to the toolbar.
                        if (await buttons.nth(i).isDisabled()) continue;
                        const box = await buttons.nth(i).boundingBox();
                        for (const dx of [-6, 6]) for (const dy of [-9, 5, 9, 12]) for (const radius of [1, 16]) {
                            await page.evaluate(() => { window.clicked = []; });
                            const point = {x: box.x + box.width / 2 + dx, y: box.y + box.height / 2 + dy, radiusX: radius, radiusY: radius};
                            await cdp.send('Input.dispatchTouchEvent', {type: 'touchStart', touchPoints: [point]});
                            await cdp.send('Input.dispatchTouchEvent', {type: 'touchEnd', touchPoints: []});
                            await page.waitForFunction(() => window.clicked.length, null, {timeout: 2000});
                            const clicked = await page.evaluate(() => window.clicked);
                            if (clicked.length !== 1 || clicked[0] !== i) wrong.push({button: i, dx, dy, radius, clicked});
                        }
                    }
                    assert.deepEqual(wrong, []);
                }, {place}));
            }

            // The opaque bar below the text (window buttons, system insets) lies on top of the page, also while editing.
            if (place !== 'modal') {
                for (const gap of [-6, 0, 4, 8]) {
                    test(`${format} ${place}: a resize brings the space below the toolbar above the bottom bar, from ${gap}px (#4398)`, () => withEditor(format, async page => {
                        await aboveBottomBar(page, gap, 600);
                        await page.setViewportSize({width: 360, height: 600});
                        await page.waitForTimeout(300);
                        const count = await page.locator('.pell-actionbar .pell-button').count();
                        for (let i = 0; i < count; i++) for (const below of [2, 6, 10]) {
                            const box = await page.locator('.pell-actionbar .pell-button').nth(i).boundingBox();
                            const point = [box.x + box.width / 2, box.y + box.height + below];
                            const at = `button ${i}, ${below} px below`;
                            assert.equal(await page.evaluate(([x, y]) => document.elementFromPoint(x, y).className, point), 'below-toolbar', at);
                            await page.mouse.click(...point);
                            assert.equal(await focusLosses(page), 0, at);
                        }
                    }, {place}));
                }

                test(`${format} ${place}: a press on the bottom bar does not interrupt the writing (#4398)`, () => withEditor(format, async (page, field) => {
                    // As after a scroll by hand: nothing has moved the toolbar away from the bar.
                    await aboveBottomBar(page, 0, 640);
                    const {x, width} = await page.locator('.pell-actionbar').boundingBox();
                    for (const y of [594, 598, 602, 630]) {
                        await page.mouse.click(x + width / 2, y);
                        await page.touchscreen.tap(x + width / 2, y);
                        assert.equal(await focusLosses(page), 0, `at ${y}`);
                    }
                    assert.equal(await field.evaluate(el => el === document.activeElement), true);
                    // Nothing is being edited: the bar leaves a press alone, as before.
                    await page.locator('.pell-button.end').click();
                    await field.waitFor({state: 'detached'});
                    assert.equal(await page.evaluate(() => document.querySelector('.bottom-touch-block')
                        .dispatchEvent(new MouseEvent('mousedown', {bubbles: true, cancelable: true}))), true);
                }, {place}));
            }

            test(`${format} ${place}: replacing the document keeps the unsaved text`, () => withEditor(format, async (page, field) => {
                await page.keyboard.press('End');
                await page.keyboard.type(' typed');
                assert.deepEqual(await savedTexts(page), [], 'still within the typing pause');
                await page.evaluate(() => window.bibleView.emit('clear_document'));
                await field.waitFor({state: 'detached', timeout: 5000});
                const saved = await savedTexts(page);
                assert.equal(saved.length, 1, JSON.stringify(saved));
                assert.equal(saved[0][0], place === 'studyPad' ? 'e' : 'note');
                assert.match(saved[0][1], /one typed/);
            }, {place}));

            test(`${format} ${place}: the X is clear of the other buttons at every width (#4366)`, () => withEditor(format, async page => {
                const problems = [];
                for (const rightToLeft of [false, true]) for (const llmConfigured of [false, true]) {
                    await page.evaluate(appSettings => window.bibleView.emit('set_config', {config: {}, appSettings, initial: true}),
                        {rightToLeft, llmConfigured});
                    // HtmlEditor builds its buttons once: open the editor again.
                    await page.locator('.pell-button.end').click();
                    await page.locator('.notes-display').first().click();
                    await page.locator('.pell-actionbar').waitFor();
                    for (const width of [320, 340, 360, 384, 412]) {
                        await page.setViewportSize({width, height: 640});
                        const m = await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(() => {
                            const box = el => { const {left, right, top, bottom} = el.getBoundingClientRect(); return {left, right, top, bottom}; };
                            const bar = document.querySelector('.pell-actionbar');
                            resolve({bar: box(bar), end: box(bar.querySelector('.end')), width: window.innerWidth,
                                others: [...bar.querySelectorAll('.pell-button:not(.end)')].map(box)});
                        }))));
                        const at = `${width}px rtl=${rightToLeft} ai=${llmConfigured}`;
                        // The clear space holds over the whole height of the toolbar, also when it has two rows.
                        const gap = Math.min(...m.others.map(o => rightToLeft ? o.left - m.end.right : m.end.left - o.right));
                        if (gap < 12) problems.push(`${at}: gap ${gap}`);
                        const rows = new Set(m.others.map(o => Math.round(o.top)));
                        if (rows.size > 2) problems.push(`${at}: ${rows.size} rows`);
                        for (const b of [...m.others, m.end]) {
                            if (b.left < m.bar.left - 1 || b.right > m.bar.right + 1 || b.top < m.bar.top - 1 || b.bottom > m.bar.bottom + 1
                                || b.left < 0 || b.right > m.width) problems.push(`${at}: cut off ${JSON.stringify(b)}`);
                            if (b.right - b.left < 20) problems.push(`${at}: narrow button ${b.right - b.left}`);
                        }
                    }
                }
                assert.deepEqual(problems, []);
            }, {place}));
        }
    }

    test('a press on the toolbar is reported as one in a dialog, a press on the text is not (#4367)', () => withEditor('HTML', async page => {
        const {x, y} = await page.locator('.pell-button').first().boundingBox();
        await page.evaluate(() => { window.calls = []; });
        await page.touchscreen.tap(x + 5, y + 5);
        await page.touchscreen.tap(180, 600);
        assert.deepEqual(await page.evaluate(() => window.calls.filter(c => c[0] === 'reportPressInModal').map(c => c[1])), [true, false]);
    }));

    for (const format of FORMATS) {
        // On Android a long press on B selected that letter, and the selected word of the text was lost. Headless Chromium
        // selects nothing by a long press, so only the property is checked here.
        test(`${format}: nothing on the toolbar can be selected (#4416)`, () => withEditor(format, async page => {
            const selectable = await page.locator('.pell-actionbar').evaluate(bar => [bar, ...bar.querySelectorAll('*')]
                .filter(el => getComputedStyle(el).userSelect !== 'none').map(el => el.outerHTML));
            assert.deepEqual(selectable, []);
        }));
    }

    test('the touch blocker at the end of the page does not cover a dialog that is not edited (#4416)', () => withEditor('HTML', async (page, field) => {
        await page.evaluate(() => window.bibleView.emit('set_config',
            {config: {}, appSettings: {isBottomWindow: true, bottomOffset: 0}, initial: true}));
        await page.locator('.pell-button.end').click();
        await field.waitFor({state: 'detached'});
        await page.waitForTimeout(DOUBLE_TAP);
        const note = await page.locator('.modal-content').boundingBox();
        const blocker = await page.locator('.invisible-bottom-touch-block').boundingBox();
        const y = note.y + note.height - 4;
        assert.ok(y > blocker.y, JSON.stringify({note, blocker}));
        // Beside the dialog it still takes a swipe to the home screen.
        assert.match(await page.evaluate(([x, y]) => document.elementFromPoint(x, y).className, [15, blocker.y + 5]), /invisible-bottom-touch-block/);
        await page.touchscreen.tap(note.x + note.width / 2, y);
        await page.waitForTimeout(DOUBLE_TAP);
        assert.equal(await page.locator('.modal-content').count(), 1, 'the note stays open');
    }));

    for (const format of FORMATS) {
        test(`${format}: the selection handles below the last line do not cover the buttons`, () => withEditor(format, async (page, field) => {
            const [text, button] = await Promise.all([field, page.locator('.pell-button').first()].map(l => l.boundingBox()));
            // Android's handles are about 22 px high and start at the bottom of the text; the field has 5 px of padding.
            assert.ok(button.y - (text.y + text.height - 5) >= 24, JSON.stringify({text, button}));
        }));
    }

    for (const format of FORMATS) {
        test(`${format}: a very low view leaves its room to the text, not to the space below the toolbar (#4398, #3870)`, () => withEditor(format, async (page, field) => {
            await page.evaluate(() => window.bibleView.emit('set_config',
                {config: {}, appSettings: {isBottomWindow: true, topOffset: 0, bottomOffset: 0}, initial: true}));
            const space = async height => {
                await page.setViewportSize({width: 640, height});
                await page.waitForTimeout(200);
                const [text, below] = await Promise.all([field, page.locator('.below-toolbar')].map(l => l.evaluate(el => el.getBoundingClientRect().height)));
                return {text, below};
            };
            const low = await space(160);
            assert.equal(low.below, 0, JSON.stringify(low));
            assert.ok(low.text >= 27, JSON.stringify(low));
            assert.equal((await space(259)).below, 0);
            assert.equal((await space(260)).below, 12);
        }, {notes: Array.from({length: 30}, (_, i) => `line ${i}`).join(format === 'HTML' ? '<br>' : '\n')}));
    }

    for (const format of FORMATS) for (const place of ['myNotes', 'studyPad']) {
        test(`${format} ${place}: a very low view keeps the space below the toolbar, which takes nothing from the text here (#4398)`, () => withEditor(format, async page => {
            await page.setViewportSize({width: 640, height: 160});
            assert.equal((await page.locator('.below-toolbar').boundingBox()).height, 12);
        }, {place}));
    }

    for (const [name, title] of [['numbered', 'Ordered List'], ['bullet', 'Unordered List']]) {
        test(`HTML: the ${name} list button keeps the caret where it was, on and off`, () => withEditor('HTML', async (page, field) => {
            await page.keyboard.press('End');
            const button = page.locator(`.pell-button[title="${title}"]`);
            await button.tap();
            await page.keyboard.type('two');
            assert.equal((await text('HTML', field)).trim(), 'onetwo');
            await button.tap();
            await page.keyboard.type('three');
            assert.equal((await text('HTML', field)).trim(), 'onetwothree');
        }));
    }
});
