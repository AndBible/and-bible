/*
 * Copyright (c) 2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 *
 * AndBible is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software Foundation,
 * either version 3 of the License, or (at your option) any later version.
 *
 * AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndBible.
 * If not, see http://www.gnu.org/licenses/.
 */


// Functions that the bundled libraries call but the oldest supported WebView (83) lacks (#4342). main.ts imports this
// before anything else, because the `color` library calls Object.hasOwn while its module loads. Syntax and CSS need
// nothing here: the build rewrites them. webview-compat.spec.ts tells when a dependency update needs one more.

function define(target: object, name: string, value: unknown) {
    if (!(name in target)) Object.defineProperty(target, name, {value, configurable: true, writable: true});
}

/** WebView 93; used by `color` and `marked`. */
define(Object, "hasOwn", (object: object, key: PropertyKey) => Object.prototype.hasOwnProperty.call(object, key));

/** WebView 92; used by `marked`. */
function at(this: ArrayLike<unknown>, index: number) {
    const i = Math.trunc(index) || 0;
    return this[i < 0 ? this.length + i : i];
}
define(Array.prototype, "at", at);
define(String.prototype, "at", at);

export {};
