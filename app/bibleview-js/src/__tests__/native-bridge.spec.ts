import {describe, it, expect, beforeEach, vi} from "vitest";
import {readFileSync} from "node:fs";
import {resolve} from "node:path";
import {installNativeBridge} from "@/bridge/native-bridge";
import {adoptDocumentGeneration, resetDocumentGeneration} from "@/bridge/document-generation";

type AnyWindow = Omit<Window, "android"> & Record<string, any>;
const w = window as AnyWindow;

function reset() {
    resetDocumentGeneration();
    delete w.android;
    delete w.androidBridge;
    delete w.webkit;
    delete w.__activeLanguages__;
    document.documentElement.classList.remove("desktop-host", "ios-host", "mac-host");
}

describe("native bridge", () => {
    beforeEach(reset);

    it("posts JSON text to androidBridge on Android", () => {
        const posted: string[] = [];
        w.androidBridge = {postMessage: (m: string) => posted.push(m), getActiveLanguages: () => '["fi"]'};
        installNativeBridge(w);
        w.android.addBookmark("KJV", 1, 2, false);
        expect(posted).toEqual(['{"method":"addBookmark","args":["KJV",1,2,false],"documentGeneration":0}']);
    });

    it("marks the document as desktop-host only for the desktop shim", () => {
        const root = document.documentElement;
        w.androidBridge = {postMessage: () => {}, getActiveLanguages: () => '["en"]'};
        installNativeBridge(w);
        expect(root.classList.contains("desktop-host")).toBe(false);

        reset();
        w.webkit = {messageHandlers: {bridge: {postMessage: () => {}}}};
        installNativeBridge(w);
        expect(root.classList.contains("desktop-host")).toBe(false);

        reset();
        w.androidBridge = {postMessage: () => {}, getActiveLanguages: () => '["en"]', desktop: true};
        installNativeBridge(w);
        expect(root.classList.contains("desktop-host")).toBe(true);
    });

    it("marks the document as ios-host only for the WKWebView transport", () => {
        const root = document.documentElement;
        w.webkit = {messageHandlers: {bridge: {postMessage: () => {}}}};
        installNativeBridge(w);
        expect(root.classList.contains("ios-host")).toBe(true);

        reset();
        w.androidBridge = {postMessage: () => {}, getActiveLanguages: () => '["en"]'};
        installNativeBridge(w);
        expect(root.classList.contains("ios-host")).toBe(false);

        reset();
        w.androidBridge = {postMessage: () => {}, getActiveLanguages: () => '["en"]', desktop: true};
        installNativeBridge(w);
        expect(root.classList.contains("ios-host")).toBe(false);
    });

    it("posts objects to webkit.messageHandlers.bridge on iOS", () => {
        const posted: unknown[] = [];
        w.webkit = {messageHandlers: {bridge: {postMessage: (m: unknown) => posted.push(m)}}};
        installNativeBridge(w);
        w.android.scrolledToOrdinal("KJVA:Eph.2", 36300);
        w.android.setClientReady();
        expect(posted).toEqual([
            {method: "scrolledToOrdinal", args: ["KJVA:Eph.2", 36300], documentGeneration: 0},
            {method: "setClientReady", args: [], documentGeneration: 0},
        ]);
    });

    it("prefers androidBridge when both transports exist", () => {
        const android: string[] = [];
        const ios: unknown[] = [];
        w.androidBridge = {postMessage: (m: string) => android.push(m), getActiveLanguages: () => "[]"};
        w.webkit = {messageHandlers: {bridge: {postMessage: (m: unknown) => ios.push(m)}}};
        installNativeBridge(w);
        w.android.toast("x");
        expect(android).toHaveLength(1);
        expect(ios).toHaveLength(0);
    });

    it("sends undefined arguments as null", () => {
        const posted: any[] = [];
        w.webkit = {messageHandlers: {bridge: {postMessage: (m: unknown) => posted.push(m)}}};
        installNativeBridge(w);
        w.android.helpDialog("c", undefined);
        expect(posted[0].args).toEqual(["c", null]);
    });

    it("answers getActiveLanguages synchronously from androidBridge", () => {
        const posted: string[] = [];
        w.androidBridge = {postMessage: (m: string) => posted.push(m), getActiveLanguages: () => '["fi","en"]'};
        installNativeBridge(w);
        expect(JSON.parse(w.android.getActiveLanguages())).toEqual(["fi", "en"]);
        expect(posted).toEqual([]);
    });

    it("answers getActiveLanguages from the injected global on iOS, defaulting to english", () => {
        w.webkit = {messageHandlers: {bridge: {postMessage: () => {}}}};
        installNativeBridge(w);
        expect(JSON.parse(w.android.getActiveLanguages())).toEqual(["en"]);
        w.__activeLanguages__ = '["de"]';
        expect(JSON.parse(w.android.getActiveLanguages())).toEqual(["de"]);
    });

    it("noTransportDoesNotThrowOrRecurse", () => {
        installNativeBridge(w);
        const original = console.warn;
        const spy = vi.fn((...a: unknown[]) => { if (spy.mock.calls.length < 5) w.android.console("warn", String(a)); });
        console.warn = spy;
        try {
            expect(() => w.android.toast("x")).not.toThrow();
        } finally {
            console.warn = original;
        }
        expect(spy).not.toHaveBeenCalled();
    });

    it("forwards window errors as console calls", () => {
        const posted: any[] = [];
        w.webkit = {messageHandlers: {bridge: {postMessage: (m: unknown) => posted.push(m)}}};
        installNativeBridge(w);
        window.dispatchEvent(new ErrorEvent("error", {message: "boom", filename: "a.js", lineno: 3}));
        expect(posted).toContainEqual({method: "console", args: ["error", "boom (a.js:3)"], documentGeneration: 0});
    });

    it("forwards exactly one error after repeated installation and proxy recreation", () => {
        const posted: unknown[] = [];
        w.webkit = {messageHandlers: {bridge: {postMessage: (m: unknown) => posted.push(m)}}};
        installNativeBridge(w);
        const first = w.android;
        installNativeBridge(w);
        expect(w.android).toBe(first);
        // Recreating the proxy must not register a second global listener.
        delete w.android;
        installNativeBridge(w);
        window.dispatchEvent(new ErrorEvent("error", {message: "once", filename: "b.js", lineno: 1}));
        expect(posted).toEqual([{method: "console", args: ["error", "once (b.js:1)"], documentGeneration: 0}]);
    });

    it("forwards unhandled rejections once through the current transport", () => {
        const ios: unknown[] = [];
        const android: string[] = [];
        w.webkit = {messageHandlers: {bridge: {postMessage: (m: unknown) => ios.push(m)}}};
        installNativeBridge(w);
        w.androidBridge = {postMessage: (m: string) => android.push(m), getActiveLanguages: () => "[]"};
        // jsdom does not expose PromiseRejectionEvent; dispatch the browser event with its reason.
        const event = Object.assign(new Event("unhandledrejection"), {reason: "rejected later"});
        window.dispatchEvent(event);
        expect(android).toEqual(['{"method":"console","args":["error","unhandled rejection: rejected later"],"documentGeneration":0}']);
        expect(ios).toEqual([]);
    });

    it("installs over Chromium's Android namespace and forwards startup once", () => {
        const posted: string[] = [];
        const webview = {getExperimentalMediaIntegrityTokenProvider: () => {}};
        class Android {}
        Object.defineProperty(Android.prototype, "webview", {get: () => webview});
        const namespace = new Android();
        expect(Object.keys(namespace)).toEqual([]);
        Object.defineProperty(w, "android", {value: namespace, writable: true, configurable: true});
        w.androidBridge = {postMessage: (m: string) => posted.push(m), getActiveLanguages: () => '["en"]'};

        installNativeBridge(w);
        expect(typeof w.android.setClientReady).toBe("function");
        w.android.setClientReady();
        const proxy = w.android;
        installNativeBridge(w);
        expect(w.android).toBe(proxy);
        expect(w.android.webview).toBe(webview);
        window.dispatchEvent(new ErrorEvent("error", {message: "startup", filename: "main.js", lineno: 1}));
        expect(posted).toEqual([
            '{"method":"setClientReady","args":[],"documentGeneration":0}',
            '{"method":"console","args":["error","startup (main.js:1)"],"documentGeneration":0}',
        ]);
    });

    it("does not replace a genuine legacy AndBible bridge", () => {
        const existing = {setClientReady: () => {}, toast: () => {}};
        w.android = existing;
        installNativeBridge(w);
        expect(w.android).toBe(existing);
    });

    it("is not mistaken for a thenable, serialisable or iterable object", () => {
        installNativeBridge(w);
        expect(w.android.then).toBeUndefined();
        expect(w.android.toJSON).toBeUndefined();
        expect(w.android[Symbol.iterator]).toBeUndefined();
        expect(JSON.stringify({a: w.android})).toBe('{"a":{}}');
    });

    it("is the first import of main.ts after the polyfills, which touch no bridge", () => {
        const imports = readFileSync(resolve(__dirname, "../main.ts"), "utf8").split("\n").filter(l => l.startsWith("import "));
        expect(imports[0]).toMatch(/^import "@\/polyfills";/);
        expect(imports[1]).toBe('import "@/bridge/native-bridge";');
        const polyfills = readFileSync(resolve(__dirname, "../polyfills.ts"), "utf8");
        expect(polyfills).not.toMatch(/^import |window/m);
    });
});

describe("native bridge document generation (#3975)", () => {
    beforeEach(reset);

    it("every call carries the generation of the current document, on both transports", async () => {
        const android: string[] = [];
        w.androidBridge = {postMessage: (m: string) => android.push(m), getActiveLanguages: () => "[]"};
        installNativeBridge(w);
        await adoptDocumentGeneration(12);
        w.android.scrolledToOrdinal("KJV:John.3", 5);
        expect(JSON.parse(android[0])).toEqual({method: "scrolledToOrdinal", args: ["KJV:John.3", 5], documentGeneration: 12});

        reset();
        const ios: unknown[] = [];
        w.webkit = {messageHandlers: {bridge: {postMessage: (m: unknown) => ios.push(m)}}};
        installNativeBridge(w);
        await adoptDocumentGeneration(13);
        w.android.saveState("s");
        expect(ios).toEqual([{method: "saveState", args: ["s"], documentGeneration: 13}]);
    });

    it("keeps the old generation until the cleared content has rendered away", async () => {
        const android: string[] = [];
        w.androidBridge = {postMessage: (m: string) => android.push(m), getActiveLanguages: () => "[]"};
        installNativeBridge(w);
        await adoptDocumentGeneration(4);
        const adopted = adoptDocumentGeneration(5);
        w.android.scrolledToOrdinal("", 1);
        await adopted;
        w.android.scrolledToOrdinal("", 2);
        expect(android.map(m => JSON.parse(m).documentGeneration)).toEqual([4, 5]);
    });
    describe("mac-host (#3988)", () => {
        it("is set by the native Mac user script only, never by the bridge for any host", () => {
            const root = document.documentElement;
            w.webkit = {messageHandlers: {bridge: {postMessage: () => {}}}};
            installNativeBridge(w);
            expect(root.classList.contains("mac-host")).toBe(false);
            reset();
            w.androidBridge = {postMessage: () => {}, getActiveLanguages: () => '["en"]'};
            installNativeBridge(w);
            expect(root.classList.contains("mac-host")).toBe(false);
        });

        it("keeps a native-set mac-host class through installNativeBridge", () => {
            const root = document.documentElement;
            root.classList.add("mac-host");
            w.webkit = {messageHandlers: {bridge: {postMessage: () => {}}}};
            installNativeBridge(w);
            expect(root.classList.contains("mac-host")).toBe(true);
            expect(root.classList.contains("ios-host")).toBe(true);
        });

        it("common.scss forces the arrow cursor on every element and pseudo-element under mac-host", () => {
            const scss = readFileSync(resolve(__dirname, "../common.scss"), "utf8");
            const m = scss.match(/\.mac-host\s+\*,\s*\.mac-host\s+\*::before,\s*\.mac-host\s+\*::after\s*\{([^}]*)\}/);
            expect(m).not.toBeNull();
            expect(m![1].replace(/\s+/g, " ")).toContain("cursor: default !important");
            expect(m![1]).not.toContain("user-select");
        });
    });
});
