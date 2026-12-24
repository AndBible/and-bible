/*
 * Copyright (c) 2020-2022 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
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

import "@/polyfills"; // first: libraries use these while their modules load
import "@/bridge/native-bridge";
import {installReadingEscape} from "@/bridge/reading-escape";

console.log("main.ts begin");

// We will inject here callbacks / stuff that is manipulated by Android Javascript interface
import {BibleJavascriptInterface, patchAndroidConsole} from "@/composables/android";
import {createApp} from 'vue'

import BibleView from "@/components/BibleView.vue";
import {installVueWarningFilter} from "@/composables/vue-warnings";
import AmbiguousSelection from "@/components/modals/AmbiguousSelection.vue";
import LabelList from "@/components/LabelList.vue";
import BookmarkLabelActions from "@/components/modals/BookmarkLabelActions.vue";

declare global {
    interface Window {
        bibleView: any;
        bibleViewDebug: any,
        android: BibleJavascriptInterface,
        console: Console & {
            _msg: (s: string, args: string[][]) => string,
            flog: (s: string, args: string[]) => void,
        }
    }
}

window.bibleView = {};
window.bibleViewDebug = {};

patchAndroidConsole();
installReadingEscape();

console.log("main.ts after patching console");

console.log("main.ts After imports");

const app = createApp(BibleView);
installVueWarningFilter(app);
app.component("AmbiguousSelection", AmbiguousSelection);
app.component("LabelList", LabelList);
app.component("BookmarkLabelActions", BookmarkLabelActions);
console.log("main.ts After vue bootstrap. Mounting.");
app.mount('#app')
console.log("main.ts After vue mount.");
console.log("NODE_ENV", process.env.NODE_ENV);

