import assert from 'node:assert/strict';
import {after, before, describe, test} from 'node:test';
import {chromium} from 'playwright';
import {createServer} from 'vite';

// jsdom has neither layout nor scroll anchoring. Here Chromium shows that the end of a long timeline, scrolled past,
// reads one part and not all of them: an element below the list that Chromium keeps in place would leave the end of the
// list near for ever.
// Run: CHROMIUM_PATH=/opt/google/chrome/chrome node --test tests/timeline-paging.browser.mjs
const TOTAL = 1000;
const PART = 100;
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

const source = {key: 'kg', title: 'Graph', licence: 'CC BY', url: null, attribution: 'Somebody'};

/** A page with the first part of a timeline of TOTAL events, in which `window.reads` has the offsets that were read. */
async function openTimeline(t) {
    const context = await browser.newContext({viewport: {width: 390, height: 800}});
    t.after(() => context.close());
    const page = await context.newPage();
    page.setDefaultTimeout(120000); // the first page waits for Vite, longer on a busy computer
    await page.goto(origin);
    await page.waitForFunction(() => window.bibleViewDebug?.documents);
    await page.evaluate(({TOTAL, PART, source}) => {
        const all = Array.from({length: TOTAL}, (_, i) => ({
            ref: {key: `event:e${i}`, type: 'event', name: `Event ${i}`, summary: null}, kind: 'event', sort: i,
            yearFrom: null, yearTo: null, timeCertainty: 'stated', partCertainty: 'stated', book: null, bookName: null, passage: null,
        }));
        window.reads = [];
        const answers = {kgTimelineRows: (id, _key, offset, limit) => {
            window.reads.push(offset);
            setTimeout(() => window.bibleView.response(id, all.slice(offset, offset + limit)), 20);
        }};
        Object.defineProperty(window, 'android', {configurable: true, writable: true,
            value: new Proxy(answers, {get: (target, name) => target[name] ?? (() => {})})});
        window.bibleViewDebug.documents.splice(0, Infinity, {id: 'timeline', type: 'knowledge-graph', key: 'timeline/all', page: {
            type: 'timeline', scope: null, chronology: null, total: TOTAL, offset: 0, items: all.slice(0, PART), anchor: null,
            sources: [source],
        }});
    }, {TOTAL, PART, source});
    await page.locator('.kg-event').nth(PART - 1).waitFor({state: 'attached'});
    return page;
}

/** What was read and how many events the page has, when `count` are there and it has had time for many more reads. */
async function settled(page, count) {
    await page.waitForFunction(count => document.querySelectorAll('.kg-event').length >= count, count);
    await page.waitForTimeout(1500);
    return page.evaluate(() => ({reads: window.reads, events: document.querySelectorAll('.kg-event').length}));
}
const ONE_READ = {reads: [PART], events: 2 * PART};

/** Scrolls in one step until `selector` is the first thing on the screen: a little of it is above, and nothing before it is left. */
const scrollToTopOf = (page, selector) => page.evaluate(
    selector => window.scrollBy(0, document.querySelector(selector).getBoundingClientRect().top + 4), selector);

// Each has its own page, so they run side by side.
describe('the end of a long timeline', {concurrency: true}, () => {
    test('the empty space at the end of the page, where the End key goes, reads one part', async t => {
        const page = await openTimeline(t);
        assert.deepEqual((await settled(page, PART)).reads, [], 'nothing is read at the top');
        await page.keyboard.press('End');
        assert.deepEqual(await settled(page, 2 * PART), ONE_READ);
        await page.keyboard.press('End');
        assert.deepEqual(await settled(page, 3 * PART), {reads: [PART, 2 * PART], events: 3 * PART}, 'and again when asked again');
    });

    for (const [name, selector] of [['only the sources', '.kg-sources'], ['only the button and the sources', '.kg-later']]) {
        test(`${name} on the screen reads one part`, async t => {
            const page = await openTimeline(t);
            await scrollToTopOf(page, selector);
            assert.deepEqual(await settled(page, 2 * PART), ONE_READ);
        });
    }

    test('other documents keep the scroll anchoring of their end', async t => {
        const page = await openTimeline(t);
        const anchoring = () => page.evaluate(() => getComputedStyle(document.querySelector('#bottom')).overflowAnchor);
        assert.equal(await anchoring(), 'none');
        await page.evaluate(source => window.bibleViewDebug.documents.splice(0, Infinity, {
            id: 'start', type: 'knowledge-graph', key: 'start', page: {type: 'not-found', key: 'entity/x', sources: [source]},
        }), source);
        await page.locator('.kg-timeline').waitFor({state: 'detached'});
        assert.equal(await anchoring(), 'auto');
    });
});
