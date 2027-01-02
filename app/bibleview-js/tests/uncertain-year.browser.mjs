import assert from 'node:assert/strict';
import {after, before, describe, test} from 'node:test';
import {chromium} from 'playwright';
import {createServer} from 'vite';

// jsdom has no layout. Here Chromium shows that the mark after an uncertain year can be hit some way around itself and
// takes no taps of the links and buttons near it, and that its window is on the screen, clear of the mark, and closes as
// that of a footnote does: also right to left and with large text, on the timeline and on the page of a person.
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
async function show(key, content, {width = 390, fontSize = 16, rightToLeft = false, margin = 3}) {
    await page.setViewportSize({width, height: 600});
    const id = `page-${++opened}`;
    await page.evaluate(({id, key, content, fontSize, rightToLeft, margin}) => {
        window.scrollTo(0, 0);
        const debug = window.bibleViewDebug;
        Object.assign(debug.appSettings, {rightToLeft, activeWindow: true, activeSince: 0}); // only in an active one a tap closes windows
        debug.config.fontSize = fontSize;
        debug.config.marginSize = {marginLeft: margin, marginRight: margin, maxWidth: 300};
        debug.documents.splice(0, Infinity, {id, type: 'knowledge-graph', key, page: content});
    }, {id, key, content, fontSize, rightToLeft, margin});
    await settle();
}
// Two frames: the page is laid out in the new size and direction.
const settle = () => page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));

const ref = (type, name) => ({key: `${type}:${name}`, type, name, summary: null});
const SOURCES = [{key: 'kg', title: 'Graph', licence: 'CC BY', url: null, attribution: 'Somebody'}];
/** More events follow than it has, so there is a button below the last one. */
function openTimeline(options = {}) {
    const items = Array.from({length: 40}, (_, i) => ({
        ref: ref('event', `The event with the number ${i}`), kind: 'event', sort: i,
        yearFrom: -1999 + i, yearTo: i % 3 ? -1999 + i : -1950, timeCertainty: 'uncertain', partCertainty: 'stated', book: 'Gen', bookName: 'Genesis',
        passage: i === 39 ? null : {first: 1, last: 1, osis: 'Gen.1.1', name: `Gen ${i}:1-20`},
    }));
    return show('timeline/all', {
        type: 'timeline', scope: null, chronology: 'ussher', total: items.length + 1, offset: 0, items, anchor: null, sources: SOURCES,
    }, options);
}
/** With years one below the other, and links and buttons right above and below them. */
function openPerson(options = {}) {
    const item = values => ({ref: null, verses: null, label: null, role: null, certainty: 'stated', note: null, extra: {}, ...values});
    const section = (id, items) => ({id, items, total: items.length, notes: [], otherYears: []});
    const born = role => item({role, certainty: 'uncertain', extra: {yearFrom: '-1995', yearTo: '-1995', chronology: 'ussher'}});
    return show('entity/person:x', {
        type: 'entity', key: 'person:x', entityType: 'person', name: 'X', originalNames: [], aliases: [], summary: null, description: null, facts: [],
        themePaths: [], mentionBooks: [], sources: SOURCES, views: [{kind: 'timeline', key: 'timeline/entity/person:x', label: null}],
        sections: [
            section('memberOf', [item({ref: ref('group', 'A group')})]), section('time', [born('birth'), born('death')]),
            section('family.father', [item({ref: ref('person', 'F')})]),
        ],
    }, options);
}

/** The box of an element that is hit by a tap, looking from the middle of [sign] in each of the four directions. */
const measure = () => page.evaluate(() => {
    const problems = [], areas = [];
    const hit = (x, y) => document.elementFromPoint(x, y);
    const marks = [...document.querySelectorAll('.kg-doubt')];
    for (const mark of marks.length > 13 ? [...marks.slice(0, 12), marks.at(-1)] : marks) {
        mark.scrollIntoView({block: 'center'});
        const year = mark.closest('.kg-uncertain-year'), name = year.closest('.kg-event')?.querySelector('a').textContent ?? year.textContent;
        const sign = mark.querySelector('span').getBoundingClientRect(), area = mark.getBoundingClientRect();
        const x = sign.x + sign.width / 2, y = sign.y + sign.height / 2;
        const far = (dx, dy) => { let n = 0; while (n < 100 && hit(x + n * dx, y + n * dy)?.closest('.kg-doubt') === mark) n++; return n; };
        const [left, right, up, down] = [far(-1, 0), far(1, 0), far(0, -1), far(0, 1)];
        areas.push({name, width: left + right, height: up + down, nearest: Math.min(left, right, up, down)});
        for (const other of document.querySelectorAll('.kg-page a, .kg-page button:not(.kg-doubt)')) for (const r of other.getClientRects()) {
            if (r.bottom < area.top || r.top > area.bottom || r.right < area.left || r.left > area.right) continue;
            for (let px = r.left + 1; px < r.right; px += 4) for (const py of [r.top + 1, (r.top + r.bottom) / 2, r.bottom - 1]) {
                if (hit(px, py)?.closest('.kg-doubt')) problems.push(`${name}: a tap on ${other.textContent}`);
            }
        }
        // On the line of the last word, after it.
        const end = document.createRange();
        end.selectNodeContents(year.querySelector('.kg-year-end').firstChild);
        const word = end.getBoundingClientRect();
        if (sign.top > word.bottom || sign.bottom < word.top || sign.left < word.right - 2) problems.push(`${name}: the sign is not after the year`);
        if (sign.top + sign.height / 2 >= word.top + word.height / 2) problems.push(`${name}: the sign is not raised`);
    }
    return {
        problems: [...new Set(problems)], areas, wider: document.documentElement.scrollWidth - document.documentElement.clientWidth,
        width: Math.min(...areas.map(a => a.width)), height: Math.min(...areas.map(a => a.height)), nearest: Math.min(...areas.map(a => a.nearest)),
    };
});

const dialog = () => page.locator('#modals .modal-content');
/** Scrolls the [index]th mark to just inside the lower or upper edge of the screen. */
async function atEdge(index, edge) {
    await page.locator('.kg-doubt').nth(index).evaluate((e, edge) => {
        const r = e.querySelector('span').getBoundingClientRect();
        window.scrollBy(0, edge === 'lower' ? r.bottom + 4 - innerHeight : r.top - 4);
    }, edge);
    await settle();
}
/** What is wrong with the open window of the [index]th mark. */
async function problemsOf(index) {
    await dialog().locator('.kg-doubt-text').waitFor();
    await settle();
    return dialog().evaluate((e, index) => {
        const r = e.getBoundingClientRect(), sign = document.querySelectorAll('.kg-doubt')[index].querySelector('span').getBoundingClientRect();
        const text = e.querySelector('.kg-doubt-text');
        return Object.entries({
            'not on the screen': r.left < 0 || r.right > document.documentElement.clientWidth || r.top < 0 || r.bottom > innerHeight,
            'over the mark': r.top < sign.bottom && r.bottom > sign.top,
            'text cut off': text.scrollWidth > text.clientWidth || e.scrollWidth > e.clientWidth,
            'more than one': document.querySelectorAll('#modals .modal-content').length !== 1,
            'no focus': !e.contains(document.activeElement),
        }).filter(([, wrong]) => wrong).map(([name]) => name);
    }, index);
}
async function closed(index) {
    await dialog().waitFor({state: 'detached'});
    await settle();
    assert.ok(await page.locator('.kg-doubt').nth(index).evaluate(e => e === document.activeElement), 'the focus is at the mark');
}

const CASES = [
    ['a phone', {}], ['right to left', {rightToLeft: true}], ['large text', {fontSize: 32}],
    ['large text on a narrow screen right to left, without margins', {fontSize: 40, width: 300, rightToLeft: true, margin: 0}],
    ['a narrow screen without margins', {width: 230, margin: 0}], ['a wide screen', {width: 900}],
];

const PAGES = {'the timeline': [openTimeline, 6], 'the page of a person': [openPerson, 1]};

describe('the mark of an uncertain year', () => {
    for (const [pageName, [open, index]] of Object.entries(PAGES)) for (const [name, options] of CASES) {
        test(`${pageName}, ${name}: is easy to hit and leaves the links and buttons their taps`, async t => {
            await open(options);
            const found = await measure();
            t.diagnostic(`hit: ${found.width} x ${found.height} px, ${found.nearest} px from the middle of the sign`);
            assert.deepEqual(found.problems, []);
            assert.ok(found.width >= 40 && found.height >= 20 && found.nearest >= 5, JSON.stringify(found.areas));
            assert.equal(found.wider, 0, 'the page does not scroll sideways');
        });

        test(`${pageName}, ${name}: opens its window on the screen and clear of itself, by touch and by keyboard`, async () => {
            await open(options);
            const mark = page.locator('.kg-doubt').nth(index);
            for (const edge of ['lower', 'upper']) for (const press of [() => mark.locator('span').click(), () => mark.press('Enter'), () => mark.press('Space')]) {
                await atEdge(index, edge);
                await press();
                assert.deepEqual(await problemsOf(index), [], `at the ${edge} edge`);
                await page.keyboard.press('Escape');
                await closed(index);
            }
        });
    }

    test('scrolls its text where there is no room for it, and keeps its button on the screen', async () => {
        await openTimeline();
        await page.setViewportSize({width: 200, height: 290});
        for (const edge of ['lower', 'upper']) {
            await atEdge(6, edge);
            await page.locator('.kg-doubt').nth(6).press('Enter');
            await dialog().locator('.kg-doubt-text').waitFor();
            await settle();
            const at = await dialog().evaluate(e => {
                const text = e.querySelector('.kg-doubt-text'), button = e.querySelector('button').getBoundingClientRect();
                return {scrolls: text.scrollHeight > text.clientHeight, button: button.top >= 0 && button.bottom <= innerHeight};
            });
            assert.deepEqual(at, {scrolls: true, button: true}, `at the ${edge} edge`);
            await page.keyboard.press('Escape');
            await closed(6);
        }
    });

    test('closes by a tap outside and by its button, and another mark opens its own', async () => {
        await openTimeline();
        const mark = i => page.locator('.kg-doubt > span').nth(i);
        const y = () => page.evaluate(() => window.scrollY);
        await mark(6).scrollIntoViewIfNeeded();
        const before = await y();
        await mark(6).click();
        await problemsOf(6);
        await page.locator('.kg-rail').nth(6).click();
        await closed(6);
        await mark(6).click();
        await dialog().locator('button').click();
        await closed(6);
        await mark(6).click();
        await problemsOf(6);
        await mark(5).click();
        assert.deepEqual(await problemsOf(5), []);
        await page.keyboard.press('Escape');
        await closed(5);
        assert.equal(await y(), before, 'the page did not move');
    });
});
