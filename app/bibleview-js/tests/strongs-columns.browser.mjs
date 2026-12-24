import assert from 'node:assert/strict';
import {after, before, test} from 'node:test';
import {chromium} from 'playwright';
import {createServer} from 'vite';

// jsdom does not lay out grids. Exercise the real Vue page in Chromium instead (#4343).
// Run: CHROMIUM_PATH=/opt/google/chrome/chrome node --test tests/strongs-columns.browser.mjs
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

const strongsDictionaries = ['StrongsGreek', 'StrongsRealGreek', 'AbbottSmith', 'Dodson', 'Thayer', 'Mickelson',
    'LiddellScott', 'BDBGreek'];
const morphDictionaries = ['Packard', 'Robinson'];

/** Opens a page in mobile layout (the page can grow wider than the viewport, as in the WebView) with a Strong's entry. */
async function openStrongs({width, height, direction = 'ltr'}) {
    const context = await browser.newContext({viewport: {width, height}, isMobile: true, hasTouch: true});
    const page = await context.newPage();
    await page.goto(origin);
    await page.waitForFunction(() => window.bibleViewDebug?.documents);
    await page.evaluate(({strongs, morph, direction}) => {
        // BibleView's root has its own dir attribute, so setting it on <html> would mirror nothing.
        window.bibleViewDebug.appSettings.rightToLeft = direction === 'rtl';
        window.bibleViewDebug.config.marginSize = {marginLeft: 3, marginRight: 3, maxWidth: 170};
        const fragment = (keyName, book, features) => ({
            key: `${book}--${keyName}`, keyName, bookInitials: book, bookAbbreviation: book, osisRef: keyName,
            v11n: 'KJVA', bookCategory: 'DICTIONARY', isNewTestament: true, features, ordinalRange: [0, 1],
            language: 'en', direction: 'ltr', hasStrongs: false,
            xml: `<div>${'God; a deity, the supreme Divinity. '.repeat(12)}</div>`,
        });
        window.bibleViewDebug.documents.splice(0, Infinity, {
            id: 'strongs-columns-test', type: 'multi', contentType: 'strongs', compare: false, state: null,
            osisFragments: [
                ...strongs.map(book => fragment('2316', book, {type: 'greek', keyName: '2316'})),
                ...morph.map(book => fragment('N-GSM', book, {})),
            ],
        });
    }, {strongs: strongsDictionaries, morph: morphDictionaries, direction});
    await page.locator('.find-all a').waitFor();
    return {page, context};
}

/** What a tap near the right end of the "Find all occurrences" link hits, after the margins are recalculated. */
async function tapFindAll(page) {
    // The margins are recalculated from window.innerWidth, which follows an overflowing page in mobile layout.
    await page.evaluate(() => window.dispatchEvent(new Event('resize')));
    await page.waitForTimeout(100);
    const link = page.locator('.find-all a');
    await link.scrollIntoViewIfNeeded();
    return link.evaluate(el => {
        const rect = el.getBoundingClientRect();
        const hit = document.elementFromPoint(rect.right - 3, (rect.top + rect.bottom) / 2);
        return {isLink: hit === el, hit: hit?.className, right: rect.right, width: document.documentElement.clientWidth};
    });
}

/** scrollWidth alone does not show a right-to-left page overflowing, so the columns' edges are measured too. */
const overflow = page => page.evaluate(() => {
    const columns = [...document.querySelectorAll('.strongs-column, .morph-column')].map(c => c.getBoundingClientRect());
    return {scrollWidth: document.documentElement.scrollWidth, clientWidth: document.documentElement.clientWidth,
        left: Math.min(...columns.map(r => r.left)), right: Math.max(...columns.map(r => r.right))};
});
const fits = size => size.scrollWidth <= size.clientWidth && size.left >= 0 && size.right <= size.clientWidth;

for (const direction of ['ltr', 'rtl']) {
    test(`two columns fit a wide pane with many dictionaries (${direction})`, async () => {
        const {page, context} = await openStrongs({width: 750, height: 370, direction});
        try {
            const before = await overflow(page);
            const mirrored = await page.evaluate(() => document.querySelector('.morph-column').getBoundingClientRect().left
                < document.querySelector('.strongs-column').getBoundingClientRect().left);
            assert.equal(mirrored, direction === 'rtl');
            // In RTL the page overflows to the left, away from the page-turn zone: there fits() is what guards.
            const tap = await tapFindAll(page);
            assert.ok(fits(before), `page overflows: ${JSON.stringify(before)}`);
            assert.ok(tap.isLink, `tap misses the link: ${JSON.stringify(tap)}`);

            // The strip scrolls inside its column, and the last tab can be reached and selected.
            const strip = page.locator('.strongs-column .tab-navigation');
            const last = strip.locator('.tab-button').last();
            await last.click();
            const metrics = await strip.evaluate(el => {
                const tab = el.querySelector('.tab-button:last-child').getBoundingClientRect();
                const own = el.getBoundingClientRect();
                return {scrolls: el.scrollWidth > el.clientWidth, left: tab.left - own.left, right: own.right - tab.right,
                    selected: el.querySelector('.tab-button:last-child').getAttribute('aria-selected')};
            });
            assert.equal(metrics.scrolls, true, JSON.stringify(metrics));
            assert.ok(metrics.left >= -1 && metrics.right >= -1, `last tab not reachable: ${JSON.stringify(metrics)}`);
            assert.equal(metrics.selected, 'true');
        } finally {
            await context.close();
        }
    });
}

test('a narrow pane keeps the one-column layout', async () => {
    const {page, context} = await openStrongs({width: 370, height: 750});
    try {
        const size = await overflow(page);
        assert.ok(fits(size), `page overflows: ${JSON.stringify(size)}`);
        const [strongs, morph] = await page.evaluate(() => ['.strongs-column', '.morph-column'].map(s => {
            const rect = document.querySelector(s).getBoundingClientRect();
            return {left: rect.left, width: rect.width, top: rect.top, bottom: rect.bottom};
        }));
        assert.ok(morph.top >= strongs.bottom, JSON.stringify({strongs, morph}));
        assert.equal(morph.width, strongs.width);
    } finally {
        await context.close();
    }
});
