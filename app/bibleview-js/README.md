# BibleView-JS

Vue 3 and TypeScript Bible rendering, bundled with Vite for the native WebView.
Use Node.js 24 (at least 24.15.0 for the current development dependencies).

## Development

```sh
npm ci
npm run dev
```

## Validation

```sh
npm run test:ci
npm run lint
npm run type-check
npm run build-debug
npm run build-production
```

`npm run build` checks types and builds in parallel. `npm run lint-fix` applies
ESLint fixes. The flat configuration in `eslint.config.mjs` preserves the Vue
essential and TypeScript base rules; it does not opt into the opinionated
TypeScript recommended preset.

## Oldest supported WebView

The bundle must run on Android System WebView 83: `MINIMUM_WEBVIEW` in `vite.config.mts`, equal to
`MINIMUM_WEBVIEW_MAJOR_VERSION` in `StartupActivity.kt`. The build rewrites newer syntax and CSS;
`src/polyfills.ts` adds the few missing functions. `webview-compat.spec.ts` builds the production bundle and
looks up what it uses in MDN's `browser-compat-data`. When it fails after a change or a dependency update:

- a function that is really called: add a small polyfill and list it in `POLYFILLED`;
- a guarded use, a library's own method with the same name, or decoration: add it to `ALLOWED_JS` or `ALLOWED_CSS` with the reason;
- CSS: write it in an older form (watch out for logical `inset-inline-*`, which the build turns into a `:lang()` guess).

The data is only as new as the installed package, so update `@mdn/browser-compat-data` with the other dependencies.
What the check cannot see is listed in `tools/webview-compat.mts`; test on a real old WebView after a large update
(`docs/emulator-and-webview-debugging.md`).

## Dependency maintenance

Keep the existing `~` ranges and the exact Playwright pin when updating dependencies;
commit `package-lock.json`. Update Vue's runtime, compiler and reactivity packages
together. `vuedraggable` must stay on its Vue 3-compatible 4.x line: the registry's
`latest` tag still points to the Vue 2 line.

TypeScript 6 is intentional. Although `vue-tsc` declares a broad TypeScript peer
range, `@typescript-eslint/parser` 8.72.1 supports TypeScript below 6.1, not 7.
Node types stay on the supported Node 24 runtime line.

The development-only `glob` and `minimatch` overrides select patched versions while
upstream lint tooling still requests older majors. Revisit them when upstream
requirements catch up. Verify the complete validation commands after changing them.

### Third-party code in the map

The knowledge graph map uses [Leaflet](https://leafletjs.com) 1.9.4 (BSD-2-Clause), pinned exactly. It is a chunk of
its own (`kg-leaflet`), loaded when a map is opened. The production build drops the licence comment of its source, so
the copyright line and the licence are here:

```text
BSD 2-Clause License

Copyright (c) 2010-2023, Volodymyr Agafonkin
Copyright (c) 2010-2011, CloudMade
All rights reserved.

Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions are met:

1. Redistributions of source code must retain the above copyright notice, this
   list of conditions and the following disclaimer.

2. Redistributions in binary form must reproduce the above copyright notice,
   this list of conditions and the following disclaimer in the documentation
   and/or other materials provided with the distribution.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE
FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL
DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR
SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER
CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY,
OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
```

### Security audit snapshot (2026-11-01)

`npm audit --json` reports vulnerable package nodes (including dependent packages),
not the number of unique advisories. For this update:

| Stage | Vulnerable nodes | Unique advisories | Packages with direct advisory records |
| --- | ---: | ---: | ---: |
| Original lockfile | 58 (32 moderate, 22 high, 4 critical) | 124 | 29 |
| Compatible security updates | 56 (52 moderate, 2 high, 2 critical) | 13 | 8 |
| Final lockfile | 34 (33 moderate, 1 high, 0 critical) | 8 | 4 |

The remaining findings are **only inside npm 12.2.1's bundled dependencies**:
`glob`, `minimatch`, `ip-address` and `undici`. The latest npm release still bundles
these affected versions; npm overrides do not replace bundled dependencies.
Keep this limitation visible rather than removing the build's local npm dependency
merely to hide it from the lockfile scanner. Recheck when npm publishes a fix.

`npm audit --omit=dev` reports **zero vulnerabilities**. Vitest 5 removes the old
vulnerable worker/mocker dependency chain; the sanitizer, lodash and Playwright
advisories are also addressed. OSV Scanner was not installed, so the counts above
come from npm audit and should not be compared directly with another scanner's counts.

The original suite has 699 passing tests and 3 skips across 46 files. The updated
suite has 702 passing tests and the same 3 skips across 47 files, including new
checks of actual FontAwesome SVG rendering, legacy aliases and custom icons.
FontAwesome 7, Sass, Vue, Vite, Color and Marked can affect rendered output:
the Android Roborazzi gate belongs to the integrating change, in addition to
building the APK with its embedded bundle.
