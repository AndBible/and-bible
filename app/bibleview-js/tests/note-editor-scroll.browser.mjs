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
