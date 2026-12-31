import assert from 'node:assert/strict';
import {after, before, test} from 'node:test';
import {chromium} from 'playwright';
import {createServer} from 'vite';

// jsdom cannot check which box actually scrolls after the viewport shrinks.
// Run: CHROMIUM_PATH=/opt/google/chrome/chrome node --test tests/note-editor-scroll.browser.mjs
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

/** The note moves by 5 px a frame after its editor opened, and again with the viewport: waits until all of it is still. */
async function layoutSettled(page, selector) {
    await page.evaluate(async selector => {
        const boxes = () => JSON.stringify([innerHeight, ...[selector, '.pell-actionbar'].map(s =>
            document.querySelector(`.editor-container ${s}`).getBoundingClientRect())]);
        for (let last = boxes(), still = 0, frames = 0; still < 10; frames++) {
            if (frames > 300) throw new Error(`the note never stands still: ${last}`);
            await new Promise(resolve => requestAnimationFrame(resolve));
            const now = boxes();
            still = now === last ? still + 1 : 0;
            last = now;
        }
    }, selector);
}

for (const [format, selector] of [['MARKDOWN', 'textarea'], ['HTML', '[contenteditable=true]']]) {
    test(`a long ${format} bookmark note scrolls its editing field without moving the reading position`, async () => {
        const page = await browser.newPage({viewport: {width: 412, height: 794}, isMobile: true, hasTouch: true});
        try {
            await page.goto(`${origin}?lang=en-US`);
            await page.waitForFunction(() => window.bibleView?.emit && window.bibleViewDebug?.bookmarks);
            await page.evaluate(format => {
                const paragraphs = Array.from({length: 8}, (_, i) =>
                    `Paragraph ${i + 1}: A study note can describe the context of a passage and explain how the ideas fit together.`);
                const readingText = document.createElement('div');
                readingText.style.height = '3000px';
                document.body.append(readingText);
                window.scrollTo(0, 860);
                window.bibleView.emit('add_or_update_bookmarks', [{
                    id: 'existing-note', type: 'bookmark', labels: [],
                    verseRangeAbbreviated: 'Luke 1:46', text: 'My soul magnifies the Lord',
                    notesContentType: format,
                    notes: format === 'MARKDOWN' ? paragraphs.join('\n\n') : paragraphs.map(p => `<p>${p}</p>`).join(''),
                }]);
                window.bibleView.emit('bookmark_clicked', 'existing-note', {openNotes: true});
            }, format);
            await page.locator('.notes-display p').first().tap();
            const field = page.locator(`.editor-container ${selector}`);
            await field.waitFor();
            // Match the reading host reducing the WebView height when the keyboard opens.
            await page.setViewportSize({width: 412, height: 458});
            const toolbar = page.locator('.editor-container .pell-actionbar');
            await layoutSettled(page, selector);
            const fieldBox = await field.boundingBox();
            const toolbarBox = await toolbar.boundingBox();
            assert.ok(fieldBox.y + fieldBox.height <= toolbarBox.y + 1,
                'the focused field must fit entirely above the formatting toolbar, not be clipped by its parent');
            assert.ok(toolbarBox.y + toolbarBox.height <= 458, 'the toolbar stays inside the viewport');

            const readingY = await page.evaluate(() => window.scrollY);
            assert.equal(readingY, 860);
            await field.evaluate(el => { el.scrollTop = el.scrollHeight; });
            const scrolled = await field.evaluate(el => el.scrollTop);
            assert.ok(scrolled > 0, 'long text can be revealed inside the focused field');
            await page.touchscreen.tap(fieldBox.x + 70, fieldBox.y + fieldBox.height / 2);
            assert.equal(await field.evaluate(el => el === document.activeElement), true);
            assert.equal(await page.evaluate(() => window.scrollY), readingY);
            assert.deepEqual(await toolbar.boundingBox(), toolbarBox);

            // Resizing the textarea after a keystroke must not lose the visible part of the note.
            if (format === 'MARKDOWN') {
                const beforeTyping = await field.evaluate(el => el.scrollTop);
                assert.ok(beforeTyping > 0);
                const beforeTypingText = await field.inputValue();
                await page.keyboard.type('x');
                assert.equal((await field.inputValue()).length, beforeTypingText.length + 1);
                assert.equal(await field.evaluate(el => el.scrollTop), beforeTyping);
                assert.equal(await page.evaluate(() => window.scrollY), readingY);
                assert.equal(await page.evaluate(() => window.scrollY), readingY);

                // The caret is not near the visible part here (a synthetic input does not scroll it
                // into view), so only autoResize's own height reset could move the field's scroll.
                const scrolledAway = await field.evaluate(el => {
                    el.setSelectionRange(0, 0);
                    el.scrollTop = el.scrollHeight;
                    return el.scrollTop;
                });
                assert.ok(scrolledAway > 0);
                await field.evaluate(el => {
                    window.resizes = 0;
                    new MutationObserver(records => { window.resizes += records.length; }).observe(el, {attributes: true, attributeFilter: ['style']});
                    el.value += ' y';
                    el.dispatchEvent(new Event('input', {bubbles: true}));
                });
                await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
                assert.ok((await field.inputValue()).endsWith(' y'));
                assert.ok(await page.evaluate(() => window.resizes) > 0, 'autoResize must have run');
                assert.equal(await field.evaluate(el => el.scrollTop), scrolledAway,
                    'resizing the textarea must keep its own scroll position');
            }
        } finally {
            await page.close();
        }
    });
}

// #4436: the keyboard leaves a small view. The toolbar is at the end of the note; the cursor is where the user tapped.
for (const kind of ['textarea', 'contenteditable']) {
    for (const [line, expected] of [[4, 'the cursor'], [29, 'the toolbar']]) {
        test(`a long inline ${kind} with the cursor on line ${line} of 30 shows ${expected}`, async () => {
            const page = await browser.newPage({viewport: {width: 412, height: 200}, isMobile: true, hasTouch: true});
            try {
                await page.goto(`${origin}?lang=en-US`);
                await page.waitForFunction(() => window.bibleView?.emit);
                const result = await page.evaluate(async ({kind, line}) => {
                    const {scrollEditorToolbarIntoView} = await import('/src/composables/editor-toolbar.ts');
                    const LINE = 20, words = Array.from({length: 30}, (_, i) => `line ${i}`);
                    const box = document.createElement('div');
                    box.style.cssText = 'position:absolute;top:0;left:0;width:300px;z-index:99';
                    const css = `display:block;box-sizing:border-box;width:300px;height:${30 * LINE + 14}px;font:14px monospace;line-height:${LINE}px;padding:7px;border:0;margin:0`;
                    box.innerHTML = kind === 'textarea' ? `<textarea style="${css}"></textarea>`
                        : `<div contenteditable="true" style="${css}">${words.map(w => `<div>${w}</div>`).join('')}</div>`;
                    const bar = document.createElement('div');
                    bar.style.height = '40px';
                    box.append(bar);
                    document.body.append(box);
                    const field = box.firstElementChild;
                    field.focus({preventScroll: true});
                    if (kind === 'textarea') {
                        field.value = words.join('\n');
                        const at = words.slice(0, line).join('\n').length + 1;
                        field.setSelectionRange(at, at);
                    } else {
                        window.getSelection().collapse(field.children[line].firstChild, 0);
                    }
                    window.scrollTo(0, 0);
                    scrollEditorToolbarIntoView(bar, 10, 0, true, true);
                    await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
                    return {
                        cursor: field.getBoundingClientRect().top + 7 + line * LINE,
                        bar: bar.getBoundingClientRect().bottom, height: innerHeight,
                    };
                }, {kind, line});
                assert.ok(result.cursor >= 10 && result.cursor < 40 || line === 29 && result.cursor < result.height,
                    `the cursor is in view: ${JSON.stringify(result)}`);
                if (line === 29) assert.ok(result.bar <= result.height, `the toolbar is in view: ${JSON.stringify(result)}`);
            } finally {
                await page.close();
            }
        });
    }
}

// #4436: a phone on its side with the on-screen keyboard leaves about 100 px, 60 px with the window buttons.
const lowViews = [
    {width: 750, height: 100, bottomOffset: 0, toolbar: true}, {width: 750, height: 140, bottomOffset: 0, toolbar: true},
    {width: 393, height: 190, bottomOffset: 40, toolbar: true}, {width: 750, height: 100, bottomOffset: 40, toolbar: false},
];
for (const {width, height, bottomOffset, toolbar} of lowViews) {
    test(`a note edited in a view of ${width} x ${height}, ${bottomOffset} px of it covered, shows its close button and the line of the cursor`, async () => {
        await Promise.all([['MARKDOWN', 'textarea'], ['HTML', '[contenteditable=true]']].map(async ([format, selector]) => {
            const page = await browser.newPage({viewport: {width, height: 390}, isMobile: true, hasTouch: true});
            try {
                await page.goto(`${origin}?lang=en-US`);
                await page.waitForFunction(() => window.bibleView?.emit && window.bibleViewDebug?.bookmarks);
                await page.evaluate(({format, bottomOffset}) => {
                    window.bibleView.emit('set_offsets', 0, bottomOffset, {immediate: true});
                    const paragraphs = Array.from({length: 6}, (_, i) => `Paragraph ${i + 1}`);
                    window.bibleView.emit('add_or_update_bookmarks', [{
                        id: 'low-note', type: 'bookmark', labels: [],
                        verseRangeAbbreviated: 'Luke 1:46', text: 'My soul magnifies the Lord',
                        notesContentType: format,
                        notes: format === 'MARKDOWN' ? paragraphs.join('\n\n') : paragraphs.map(p => `<p>${p}</p>`).join(''),
                    }]);
                    window.bibleView.emit('bookmark_clicked', 'low-note', {openNotes: true});
                }, {format, bottomOffset});
                await page.locator('.notes-display p').first().tap();
                const field = page.locator(`.editor-container ${selector}`);
                await field.waitFor();
                // The cursor goes to the end, which is out of the low field until the note shows it.
                await page.keyboard.press('Control+End');
                await page.setViewportSize({width, height});
                await layoutSettled(page, selector);
                const box = async selector => {
                    const {y, height} = await page.locator(selector).first().boundingBox();
                    return {top: y, bottom: y + height};
                };
                const visibleBottom = height - bottomOffset;
                const close = await box('.modal-toolbar button'), text = await box(`.editor-container ${selector}`);
                const state = `${format} ${JSON.stringify({close, text})}`;
                assert.ok(close.top >= 0 && close.bottom <= visibleBottom, `the close button is in view: ${state}`);
                const line = await field.evaluate(el => parseFloat(getComputedStyle(el).fontSize) * 1.2);
                assert.ok(Math.min(text.bottom, visibleBottom) - text.top >= line, `a full line of text is in view: ${state}`);
                const fromEnd = await field.evaluate(el => el.scrollHeight - el.clientHeight - el.scrollTop);
                // Below the last line: the padding, and in HTML the margin of its paragraph.
                assert.ok(fromEnd <= (format === 'HTML' ? 21 : 5), `the field shows the line of the cursor: ${fromEnd} px from its end, ${state}`);
                assert.equal(await page.locator('.editor-container .pell-actionbar').isVisible(), toolbar);
                if (toolbar) assert.ok((await box('.editor-container .pell-actionbar')).bottom <= visibleBottom, `the toolbar is in view: ${state}`);
            } finally {
                await page.close();
            }
        }));
    });
}

test('the Bible link dialog in a view of 750 x 113 shows its buttons, also with an error, and Enter submits it', async () => {
    const page = await browser.newPage({viewport: {width: 750, height: 390}, isMobile: true, hasTouch: true});
    try {
        page.setDefaultTimeout(10000);
        await page.addInitScript(() => {
            window.androidBridge = {
                postMessage: json => {
                    const {method, args: [callId, text]} = JSON.parse(json);
                    if (method === 'parseRef') window.bibleView.response(callId, text === 'John 3:16' ? 'John.3.16' : '');
                },
                getActiveLanguages: () => '["en"]',
            };
        });
        await page.goto(`${origin}?lang=en-US`);
        await page.waitForFunction(() => window.bibleView?.emit && window.bibleViewDebug?.bookmarks);
        await page.evaluate(() => {
            window.bibleView.emit('set_offsets', 0, 0, {immediate: true});
            window.bibleView.emit('add_or_update_bookmarks', [{
                id: 'link-note', type: 'bookmark', labels: [], verseRangeAbbreviated: 'Luke 1:46', text: 'My soul',
                notesContentType: 'HTML', notes: '<div>One line</div>',
            }]);
            window.bibleView.emit('bookmark_clicked', 'link-note', {openNotes: true});
        });
        await page.locator('.notes-display').tap();
        await page.locator('.editor-container [contenteditable=true]').waitFor();
        await page.setViewportSize({width: 750, height: 113});
        await layoutSettled(page, '[contenteditable=true]');
        const overlay = await page.locator('.bookmark-title .overlay').boundingBox();
        const header = await page.locator('.modal-header').boundingBox();
        assert.ok(overlay.y + overlay.height <= header.y + header.height, 'the fade of the title stays in the header');
        await page.locator('.pell-button[title="Insert bible reference"]').tap();
        const input = page.locator('.text-input'), buttons = page.locator('.modal-footer');
        await input.waitFor();
        const shown = () => page.waitForFunction(() => {
            const {bottom} = document.querySelector('.modal-footer').getBoundingClientRect();
            return bottom <= innerHeight;
        }, null, {timeout: 3000}).catch(async () => assert.fail(`the buttons are cut off: ${JSON.stringify(await buttons.boundingBox())}`));
        await shown();
        await input.fill('nothing');
        await input.press('Enter');
        await page.locator('.error').waitFor();
        await shown();
        await input.fill('John 3:16');
        await input.press('Enter');
        await input.waitFor({state: 'detached'});
        assert.match(await page.locator('.editor-container [contenteditable=true]').innerHTML(), /osis=John\.3\.16/);
    } finally {
        await page.close();
    }
});
