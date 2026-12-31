/*
 * Copyright (c) 2021-2022 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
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

import {emit, setupEventBusListener} from "@/eventbus";
import {onBeforeMount} from "vue";

export function useAddonFonts() {
    const elements: HTMLElement[] = [];

    setupEventBusListener("reload_addons", ({fontModuleNames}: { fontModuleNames: string[] }) => {
        reloadFonts(fontModuleNames, true)
    })

    // Host platforms deliver a live list with set_config; Android keeps its URL/reload_addons source.
    setupEventBusListener("set_config", ({appSettings}: {appSettings?: {fontModuleNames?: string[]}}) => {
        if (appSettings?.fontModuleNames !== undefined) reloadFonts(appSettings.fontModuleNames);
    })

    let loadedModules: string[] | undefined;
    function reloadFonts(fontModuleNames: string[], force = false) {
        if (!force && loadedModules?.length === fontModuleNames.length && loadedModules.every((name, i) => name === fontModuleNames[i])) return;
        loadedModules = [...fontModuleNames];
        for (const e of elements) {
            e.remove();
        }
        elements.splice(0);
        for (const modName of fontModuleNames) {
            const link = document.createElement("link");
            link.href = `/fonts/${encodeURIComponent(modName)}/fonts.css`;
            link.type = "text/css";
            link.rel = "stylesheet";
            document.getElementsByTagName("head")[0].appendChild(link)
            elements.push(link);
        }
        emit("addon_fonts_changed");
    }

    onBeforeMount(() => {
        const fontModuleNames = new URLSearchParams(window.location.search).get("fontModuleNames");
        if (!fontModuleNames) return
        reloadFonts(fontModuleNames.split(","));
    })
}
