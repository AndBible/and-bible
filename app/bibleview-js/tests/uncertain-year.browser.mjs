import assert from 'node:assert/strict';
import {after, before, describe, test} from 'node:test';
import {chromium} from 'playwright';
import {createServer} from 'vite';

// jsdom has no layout. Here Chromium shows that the mark after an uncertain year can be hit some way around itself and
// takes no taps of the links near it, and that the text it opens is on the screen: also right to left and with large text.
// Run: CHROMIUM_PATH=/opt/google/chrome/chrome node --test tests/uncertain-year.browser.mjs
let server;
let browser;
let page; // one for all tests: loading it is what takes time
before(async () => {
    server = await createServer({define: {'process.env.NODE_ENV': JSON.stringify('debug')}, server: {port: 0}});
    await server.listen();
    browser = await chromium.launch({executablePath: process.env.CHROMIUM_PATH, headless: true, args: ['--no-sandbox']});
    page = await browser.newPage();
    await page.goto(server.resolvedUrls.local[0], {timeout: 300000}); // waits for Vite, longer on a busy computer
    await page.waitForFunction(() => window.bibleViewDebug?.documents);
    await page.evaluate(() => {
        Object.defineProperty(window, 'android', {configurable: true, writable: true, value: new Proxy({}, {get: () => () => {}})});
        document.addEventListener('click', e => { window.tapped = e.target.closest('a')?.textContent; e.preventDefault(); });
    });
    page.setDefaultTimeout(10000);
});
after(async () => {
    await browser?.close();
    await server?.close();
});

let opened = 0;
async function openTimeline({width = 390, fontSize = 16, rightToLeft = false, margin = 3} = {}) {
    await page.setViewportSize({width, height: 600});
    const id = `timeline-${++opened}`;
    await page.evaluate(({id, fontSize, rightToLeft, margin}) => {
        window.scrollTo(0, 0);
        const debug = window.bibleViewDebug;
        debug.appSettings.rightToLeft = rightToLeft;
        debug.config.fontSize = fontSize;
        debug.config.marginSize = {marginLeft: margin, marginRight: margin, maxWidth: 300};
        const items = Array.from({length: 40}, (_, i) => ({
            ref: {key: `event:e${i}`, type: 'event', name: `The event with the number ${i}`, summary: null}, kind: 'event', sort: i,
            yearFrom: -1999 + i, yearTo: i % 3 ? -1999 + i : -1950, timeCertainty: 'uncertain', partCertainty: 'stated',
            book: 'Gen', bookName: 'Genesis', passage: {first: 1, last: 1, osis: 'Gen.1.1', name: `Gen ${i}:1-20`},
        }));
        debug.documents.splice(0, Infinity, {id, type: 'knowledge-graph', key: 'timeline/all', page: {
            type: 'timeline', scope: null, chronology: 'ussher', total: items.length, offset: 0, items, anchor: null, sources: [],
        }});
    }, {id, fontSize, rightToLeft, margin});
    // Two frames: the page is laid out in the new size and direction.
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
}

const CASES = [
    ['a phone', {}], ['right to left', {rightToLeft: true}], ['large text', {fontSize: 32}],
    ['large text on a narrow screen right to left, without margins', {fontSize: 40, width: 300, rightToLeft: true, margin: 0}],
    ['a narrow screen without margins', {width: 230, margin: 0}], ['a wide screen', {width: 900}],
];

describe('the mark of an uncertain year', () => {
    for (const [name, options] of CASES) {
        test(`${name}: is easy to hit and leaves the links their taps`, async () => {
            await openTimeline(options);
            const found = await page.evaluate(() => {
                const problems = [];
                let smallest = Infinity;
                const hit = (x, y) => document.elementFromPoint(x, y);
                for (const event of [...document.querySelectorAll('.kg-event')].slice(0, 12)) {
                    event.scrollIntoView({block: 'center'});
                    const name = event.querySelector('a').textContent;
                    const mark = event.querySelector('.kg-doubt'), sign = mark.querySelector('span').getBoundingClientRect();
                    const area = mark.getBoundingClientRect();
                    smallest = Math.min(smallest, area.width, area.height);
                    if (hit(sign.x + sign.width / 2, sign.y + sign.height / 2)?.closest('.kg-doubt') !== mark) problems.push(`${name}: the sign`);
                    for (const link of document.querySelectorAll('.kg-event a')) for (const r of link.getClientRects()) {
                        if (r.bottom < area.top || r.top > area.bottom) continue;
                        for (const x of [r.left + 1, (r.left + r.right) / 2, r.right - 1]) for (const y of [r.top + 1, (r.top + r.bottom) / 2, r.bottom - 1]) {
                            if (!link.contains(hit(x, y))) problems.push(`${name}: a tap on ${link.textContent}`);
                        }
                    }
                    // On the line of the last word, after it.
                    const end = document.createRange();
                    end.selectNodeContents(event.querySelector('.kg-year-end').firstChild);
                    const word = end.getBoundingClientRect();
                    if (sign.top > word.bottom || sign.bottom < word.top || sign.left < word.right - 2) problems.push(`${name}: the sign is not after the year`);
                    if (sign.top + sign.height / 2 >= word.top + word.height / 2) problems.push(`${name}: the sign is not raised`);
                }
                return {problems, smallest, wider: document.documentElement.scrollWidth - document.documentElement.clientWidth};
            });
            assert.deepEqual(found.problems, []);
            assert.ok(found.smallest >= 42, `${found.smallest} px`);
            assert.equal(found.wider, 0, 'the page does not scroll sideways');
        });

        test(`${name}: opens its text below the year and on the screen, by touch and by keyboard`, async () => {
            await openTimeline(options);
            const mark = page.locator('.kg-doubt').nth(6), note = page.locator('.kg-doubt-text');
            // The mark at the lower edge of the screen: below it is no room.
            await mark.evaluate(e => window.scrollBy(0, e.querySelector('span').getBoundingClientRect().bottom + 4 - innerHeight));
            await mark.locator('span').click();
            await note.waitFor();
            const at = await note.evaluate((e, rightToLeft) => {
                const r = e.getBoundingClientRect(), when = e.parentElement, range = document.createRange();
                range.selectNodeContents(e);
                const text = range.getBoundingClientRect(); // starts at the same side as the year
                return {
                    inside: r.left >= 0 && r.right <= document.documentElement.clientWidth && r.top >= 0 && r.bottom <= innerHeight,
                    below: [...when.children].filter(c => c !== e).every(c => c.getBoundingClientRect().bottom <= r.top + 1),
                    beside: Math.abs(rightToLeft ? r.right - when.getBoundingClientRect().right : r.left - when.getBoundingClientRect().left) < 1
                        && Math.abs(rightToLeft ? r.right - text.right : text.left - r.left) < parseFloat(getComputedStyle(e).fontSize),
                    touchable: [1, r.height / 2].every(y => e.contains(document.elementFromPoint(text.left + 2, r.top + y)) && e.contains(document.elementFromPoint(text.right - 2, r.top + y))),
                    cut: e.scrollWidth > e.clientWidth, count: document.querySelectorAll('.kg-doubt-text').length,
                };
            }, options.rightToLeft ?? false);
            assert.deepEqual(at, {inside: true, below: true, beside: true, touchable: true, cut: false, count: 1});

            await page.keyboard.press('Escape');
            await note.waitFor({state: 'detached'});
            await page.keyboard.press('Space');
            await note.waitFor();
            // A tap on a link below it: the text goes away, and the tap still reaches the link.
            const link = page.locator('.kg-event').nth(7).locator('a').first();
            await link.click();
            await note.waitFor({state: 'detached'});
            assert.equal(await page.evaluate(() => window.tapped), 'The event with the number 7');
            await page.keyboard.press('Tab');
            assert.ok(await page.evaluate(() => document.activeElement.classList.contains('kg-doubt')), 'the next stop of Tab is the mark');
        });
    }
});
