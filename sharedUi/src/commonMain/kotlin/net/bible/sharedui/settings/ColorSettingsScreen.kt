/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.sharedui.settings

import net.bible.sharedcore.docs.DocsLink
import net.bible.sharedui.components.AbHelpOverflowMenu
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import net.bible.sharedcore.reading.isWorkspaceColorSet
import net.bible.sharedcore.settings.ColorField
import net.bible.sharedcore.settings.ColorSettingsUiState
import net.bible.sharedcore.settings.colorFor
import net.bible.sharedui.components.AbColor
import net.bible.sharedui.components.AbColorPickerDialog
import net.bible.sharedui.components.AbConfirmDialog
import net.bible.sharedui.components.AbScaffold
import net.bible.sharedui.components.AbSliderRow
import net.bible.sharedui.components.volumeVerticalScroll
import net.bible.sharedui.theme.LocalIsDarkTheme
import net.bible.sharedui.theme.LocalUseSystemColors
import net.bible.sharedui.theme.WorkspaceColorCircle
import net.bible.sharedui.theme.WorkspaceColorCircleStyle
import net.bible.sharedui.theme.keepsDefaultWorkspaceColor
import net.bible.sharedui.theme.workspacePickerStartArgb

/**
 * Stateless port of the classic colours editor (`ColorSettingsFragment`/`colors_settings.xml`):
 * an optional workspace-colour row (hidden at window scope, per
 * `ColorsSnapshot.workspaceColorVisible`), then a "day mode" section (text/background swatches,
 * noise slider, background-image row + opacity slider) and an identical "night mode" section.
 * Every value comes from [state]; every mutation is forwarded to the host via the action lambdas,
 * which the host wires 1:1 to `ColorSettingsController`.
 *
 * The text/background/workspace swatches open [AbColorPickerDialog] (mirrors
 * [net.bible.sharedui.bookmark.LabelEditScreen]'s colour dialog), which owns its own working
 * colour and hands it back via the matching `on*Change` only when confirmed; dismissing it leaves
 * the colour unchanged. The background-image rows are always shown, even in BW/e-ink modes — this
 * is the *editor*, not the rendered WebView, which is what actually suppresses the image in
 * monochrome.
 */
@Composable
fun ColorSettingsScreen(
    state: ColorSettingsUiState,
    labels: ColorSettingsLabels,
    onUp: () -> Unit,
    onReset: () -> Unit,
    // Final fix wave, Fix 4: classic (`ColorSettings.kt`'s AlertDialog + reset_values_lead) and
    // TextDisplaySettingsScreen both confirm a colours/settings reset before firing it; this
    // screen's own reset never did (a pre-existing port-fidelity gap, not a deliberate choice --
    // see the final fix report). These three strings are the SAME resolved values
    // TextDisplaySettingsScreen already passes its own AbConfirmDialog, reused rather than
    // duplicated -- both hosts already build a TextDisplaySettingsScreenLabels for that screen.
    resetConfirmMessage: String,
    confirmLabel: String,
    cancelLabel: String,
    onColorChange: (ColorField, Int) -> Unit,
    onNoiseChange: (night: Boolean, value: Int) -> Unit,
    onWorkspaceColorChange: (Int) -> Unit,
    onWorkspaceColorReset: () -> Unit,
    onOpacityChange: (night: Boolean, value: Int) -> Unit,
    onChangeBackgroundImage: (night: Boolean) -> Unit,
) {
    val colors = state.colors
    var colorFieldDialog by remember { mutableStateOf<ColorField?>(null) }
    var workspaceDialogOpen by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }

    AbScaffold(
        title = colors.title,
        onNavigateUp = onUp,
        actions = {
            IconButton(onClick = { showResetConfirm = true }) {
                Icon(Icons.Filled.Refresh, contentDescription = labels.reset)
            }
            AbHelpOverflowMenu(DocsLink.LOOK_AND_FEEL)
        },
    ) { padding ->
        ColorSettingsContent(
            state = state,
            labels = labels,
            onColorFieldClick = { colorFieldDialog = it },
            onWorkspaceColorClick = { workspaceDialogOpen = true },
            onNoiseChange = onNoiseChange,
            onOpacityChange = onOpacityChange,
            onChangeBackgroundImage = onChangeBackgroundImage,
            modifier = Modifier.padding(padding),
        )
    }

    val field = colorFieldDialog
    if (field != null) {
        AbColorPickerDialog(
            initialColor = colors.colorFor(field),
            onConfirm = { onColorChange(field, it); colorFieldDialog = null },
            onDismiss = { colorFieldDialog = null },
        )
    }

    // Batch 4c: the colour is committed once, on OK, instead of on every slider frame. That is
    // classic's contract and it means `onWorkspaceColorChange` (which writes the setting and posts
    // WorkspaceChange.ColorEdited, re-deriving the whole seeded theme) fires once per edit, not per frame.
    // The cost is that there is no live preview of the workspace colour while picking.
    if (workspaceDialogOpen) {
        // #4149: an unset colour opens on the theme colour it stands for; confirming that unchanged
        // keeps "follow the theme" instead of storing the theme colour as a chosen one.
        val shown = workspacePickerStartArgb(colors.workspaceColor, LocalIsDarkTheme.current, LocalUseSystemColors.current)
        AbColorPickerDialog(
            initialColor = shown,
            onConfirm = {
                if (keepsDefaultWorkspaceColor(colors.workspaceColor, shown, it)) onWorkspaceColorReset()
                else onWorkspaceColorChange(it)
                workspaceDialogOpen = false
            },
            onDismiss = { workspaceDialogOpen = false },
            onResetToDefault = { onWorkspaceColorReset(); workspaceDialogOpen = false },
        )
    }

    if (showResetConfirm) {
        AbConfirmDialog(
            title = null,
            message = resetConfirmMessage,
            confirmText = confirmLabel,
            dismissText = cancelLabel,
            destructive = true,
            onConfirm = { onReset(); showResetConfirm = false },
            onDismiss = { showResetConfirm = false },
        )
    }
}

/**
 * The colours form's body: the workspace-colour row plus the day and night sections. Everything
 * [ColorSettingsScreen] renders inside its `AbScaffold`, with no scaffold of its own — extracted
 * (T8) so [ColorSettingsEditorSheet] can render the identical body as a sheet page. The two swatch
 * dialogs stay with the full-screen host ([ColorSettingsScreen]'s own `AbColorPickerDialog`s); this
 * content only ever asks for one via [onColorFieldClick]/[onWorkspaceColorClick] — never opens a
 * dialog itself, so a sheet host can push a page instead.
 *
 * [modifier] is applied OUTSIDE this Column's own `verticalScroll` (it wraps the whole `Column`,
 * before the scroll modifier in the chain) — for THIS chain order that would actually let a caller
 * bound the viewport height through it. [ColorSettingsEditorSheet] does not rely on that, though:
 * it bounds this content's height from an ancestor `Box` at its own call site instead, by
 * convention (matching [GenericSettingsEditorSheet]'s list/grid pages) and because that form stays
 * correct regardless of a content's internal chain order — see that class's kdoc for the general
 * rule. Don't read this composable's own chain order as the reason the sheet is safe; it isn't the
 * mechanism in use.
 */
@Composable
fun ColorSettingsContent(
    state: ColorSettingsUiState,
    labels: ColorSettingsLabels,
    onColorFieldClick: (ColorField) -> Unit,
    onWorkspaceColorClick: () -> Unit,
    onNoiseChange: (night: Boolean, value: Int) -> Unit,
    onOpacityChange: (night: Boolean, value: Int) -> Unit,
    onChangeBackgroundImage: (night: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    /**
     * Hoistable scroll state (round 14b §7.b). Defaulted for a concrete reason recorded in the
     * spec: this composable has THREE callers — the full-screen `ColorSettingsScreen` above,
     * `ColorSettingsEditorSheet`'s `Colors` page, and `ColorSettingsScreenGoldenTest` — and only the
     * sheet needs the state, to read `canScrollForward` for `Modifier.abBottomFade`. Hoisting the
     * scroll out of this composable would have broken the full-screen use; a defaulted parameter
     * leaves both the screen and its golden byte-identical.
     */
    scrollState: ScrollState = rememberScrollState(),
) {
    val colors = state.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .volumeVerticalScroll(scrollState)
            .padding(horizontal = 16.dp),
    ) {
        if (colors.workspaceColorVisible) {
            // The stored default is an unset sentinel, not the visible theme colour (#4149): it is
            // drawn as the default toolbar colour with a dashed "follows the theme" ring.
            // Screen readers get in words what the dashed ring shows.
            ColorSwatchRow(
                label = labels.workspaceColor,
                onClick = onWorkspaceColorClick,
                stateDescription = if (isWorkspaceColorSet(colors.workspaceColor)) null else labels.workspaceColorDefault,
            ) {
                WorkspaceColorCircle(colors.workspaceColor, size = 32.dp, style = WorkspaceColorCircleStyle.SWATCH)
            }
        }

        SectionTitle(labels.dayMode)
        ColorModeSection(
            labels = labels,
            textColor = colors.dayTextColor,
            redLetterColor = colors.dayRedLetterColor,
            backgroundColor = colors.dayBackground,
            noise = colors.dayNoise,
            backgroundImageLabel = labels.backgroundImageDay,
            backgroundImageName = colors.dayBackgroundImageName,
            opacityLabel = labels.opacityDay,
            opacity = colors.dayBackgroundImageOpacity,
            onTextColorClick = { onColorFieldClick(ColorField.DAY_TEXT) },
            onRedLetterColorClick = { onColorFieldClick(ColorField.DAY_RED_LETTERS) },
            onBackgroundColorClick = { onColorFieldClick(ColorField.DAY_BACKGROUND) },
            onNoiseChange = { onNoiseChange(false, it) },
            onOpacityChange = { onOpacityChange(false, it) },
            onChangeBackgroundImage = { onChangeBackgroundImage(false) },
        )

        SectionTitle(labels.nightMode)
        ColorModeSection(
            labels = labels,
            textColor = colors.nightTextColor,
            redLetterColor = colors.nightRedLetterColor,
            backgroundColor = colors.nightBackground,
            noise = colors.nightNoise,
            backgroundImageLabel = labels.backgroundImageNight,
            backgroundImageName = colors.nightBackgroundImageName,
            opacityLabel = labels.opacityNight,
            opacity = colors.nightBackgroundImageOpacity,
            onTextColorClick = { onColorFieldClick(ColorField.NIGHT_TEXT) },
            onRedLetterColorClick = { onColorFieldClick(ColorField.NIGHT_RED_LETTERS) },
            onBackgroundColorClick = { onColorFieldClick(ColorField.NIGHT_BACKGROUND) },
            onNoiseChange = { onNoiseChange(true, it) },
            onOpacityChange = { onOpacityChange(true, it) },
            onChangeBackgroundImage = { onChangeBackgroundImage(true) },
        )
    }
}

/** One day/night mode section: text + background swatches, a noise slider, the background-image
 *  row and its opacity slider. Shared by both modes in [ColorSettingsScreen] — only the values and
 *  the `on*` callbacks (which field/night flag they close over) differ. */
@Composable
private fun ColorModeSection(
    labels: ColorSettingsLabels,
    textColor: Int,
    redLetterColor: Int,
    backgroundColor: Int,
    noise: Int,
    backgroundImageLabel: String,
    backgroundImageName: String,
    opacityLabel: String,
    opacity: Int,
    onTextColorClick: () -> Unit,
    onRedLetterColorClick: () -> Unit,
    onBackgroundColorClick: () -> Unit,
    onNoiseChange: (Int) -> Unit,
    onOpacityChange: (Int) -> Unit,
    onChangeBackgroundImage: () -> Unit,
) {
    ColorSwatchRow(label = labels.textColor, color = textColor, onClick = onTextColorClick)
    ColorSwatchRow(label = labels.redLetterColor, color = redLetterColor, onClick = onRedLetterColorClick)
    ColorSwatchRow(label = labels.backgroundColor, color = backgroundColor, onClick = onBackgroundColorClick)
    AbSliderRow(
        label = labels.noise,
        value = noise,
        onValueChange = onNoiseChange,
        valueRange = 0f..100f,
        valueLabel = "$noise %",
        valueLabelFor = { "$it %" },
    )
    BackgroundImageRow(
        label = backgroundImageLabel,
        imageName = backgroundImageName,
        changeLabel = labels.change,
        onChange = onChangeBackgroundImage,
    )
    AbSliderRow(
        label = opacityLabel,
        value = opacity,
        onValueChange = onOpacityChange,
        valueRange = 0f..100f,
        valueLabel = "$opacity %",
        valueLabelFor = { "$it %" },
    )
}

/** A clickable coloured circle + label; opens the caller's colour-picker dialog. */
@Composable
private fun ColorSwatchRow(label: String, color: Int, onClick: () -> Unit) =
    ColorSwatchRow(label, onClick) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .background(AbColor.toComposeColor(color), CircleShape)
                .border(1.dp, MaterialTheme.colorScheme.onSurfaceVariant, CircleShape),
        )
    }

/** A clickable [circle] + label row; [stateDescription] is announced by screen readers. */
@Composable
private fun ColorSwatchRow(
    label: String,
    onClick: () -> Unit,
    stateDescription: String? = null,
    circle: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .semantics { if (stateDescription != null) this.stateDescription = stateDescription }
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        circle()
        Spacer(Modifier.width(16.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

/** The current background-image name (or "None") + a `change` button that opens the host's
 *  background-image chooser sub-screen. Always shown, in every colour mode — see the kdoc above. */
@Composable
private fun BackgroundImageRow(label: String, imageName: String, changeLabel: String, onChange: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(imageName, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(16.dp))
        TextButton(onClick = onChange) { Text(changeLabel) }
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
    )
}
