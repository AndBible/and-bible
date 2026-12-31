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

package net.bible.sharedui.reading

import androidx.compose.ui.semantics.Role
import net.bible.sharedui.components.windowControlsBand
import net.bible.sharedui.components.topBarCutoutTop
import net.bible.sharedui.theme.LocalAbColors
import net.bible.sharedui.theme.isPureMonochrome
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DrawerDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.bible.sharedcore.reading.DrawerMenuState
import net.bible.sharedui.components.fingerDragSlop
import net.bible.sharedui.components.platformScrollbar

/**
 * Classic's drawer is `wrap_content` (`navigation_drawer_with_footer.xml:29`), i.e. as wide as its
 * widest row — ~300dp in practice — while M3's `ModalDrawerSheet` defaults to a fixed 360dp. A
 * fixed classic-scale width is used instead of reproducing `wrap_content`, so the drawer does not
 * change size with the longest translated label (which would also jump between LTR and RTL).
 *
 * These nine constants are the density knobs: if a later A/B pass still reads as too roomy, tune
 * them here rather than sprinkling paddings through the tree.
 */
val ReadingDrawerWidth: Dp = 300.dp
/**
 * R3: when true (provided by the iOS host only) drawer rows grow and wrap with large text instead of keeping the
 * fixed single-line 48dp row, so nothing is clipped at XXXL / AX5. Default false = the Android behaviour.
 */
val LocalDrawerRowsGrowWithText = staticCompositionLocalOf { false }
private val DrawerRowHeight = 48.dp
private val DrawerRowHorizontalPadding = 16.dp
private val DrawerIconLabelGap = 16.dp
private val DrawerIconSize = 24.dp
private val DrawerGroupSpacing = 4.dp
private val DrawerGroupHeadingSpacing = 8.dp
private val DrawerHeaderMinHeight = 100.dp
private val DrawerHeaderTopPadding = 24.dp

/**
 * The reading view's drawer sheet: [ModalDrawerSheet] at [ReadingDrawerWidth] around [ReadingDrawerContent].
 * `ReadingHost` mounts exactly this, and the inset tests mount it too, so they see the production layout.
 *
 * Insets are the sheet's own padding, outside the scrolling column, so a scrolled menu is clipped below a
 * visible status bar instead of drawing under the clock (#3892 follow-up). See [readingDrawerWindowInsets]
 * for why the default is not Material's.
 */
@Composable
fun ReadingDrawerSheet(
    state: DrawerMenuState,
    icon: @Composable (iconKey: String) -> Painter?,
    onItemClick: (id: String) -> Unit,
    modifier: Modifier = Modifier,
    windowInsets: WindowInsets = readingDrawerWindowInsets(),
    scrollState: ScrollState = rememberScrollState(),
    open: Boolean = false,
) {
    ModalDrawerSheet(modifier = modifier.width(ReadingDrawerWidth).fingerDragSlop(Orientation.Horizontal), windowInsets = windowInsets) {
        ReadingDrawerContent(state = state, icon = icon, onItemClick = onItemClick, scrollState = scrollState, open = open)
    }
}

/**
 * Material's [DrawerDefaults.windowInsets] (system bars union display cutout, vertical and start), except that
 * while the host hides the status bar (`hide_status_bar`) the top display cutout is dropped, as the top bars do
 * ([topBarCutoutTop]). With the bar hidden `statusBars` is 0, but the camera-hole cutout is about as tall, so
 * Material's default kept an empty band of the status bar's height at the top of the menu (#3892). With no
 * host state (iOS, desktop, previews) this equals Material's default. The bottom inset keeps the footer above
 * the navigation bar (#3872). Unlike the top bars (`topBarCutoutSides()`) a top corner cutout is not cleared
 * sideways: with the bar hidden it may overlap the header's top padding, as in the legacy drawer, which padded
 * `systemBars()` only. On a Mac the iOS host moves the window controls' band out of the safe area
 * ([windowControlsBand]); the drawer opens under the controls' corner, so it keeps that band.
 */
@Composable
fun readingDrawerWindowInsets(): WindowInsets =
    WindowInsets.systemBars
        .union(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
        .union(topBarCutoutTop())
        .union(windowControlsBand())
        .only(WindowInsetsSides.Vertical + WindowInsetsSides.Start)

/**
 * The reading view's main navigation drawer content — the Compose port of classic
 * `navigation_drawer_with_footer.xml` (`NavigationView` over `R.menu.main_bible_drawer_menu`
 * + `nav_header_main.xml` header + version-text footer).
 *
 * Stateless: the item list, labels and the version string all come from [state] (built host-side by
 * `DrawerMenuStateBuilder`), and icons are resolved through [icon] — the same host-lambda shape
 * `mountComposeView` uses for `windowIcon`, which keeps this file free of Android types.
 *
 * Captured directly by `ReadingDrawerGoldenTest`: never force-open the real `ModalNavigationDrawer`
 * in a Roborazzi capture, it hangs.
 *
 * @param open the drawer is on screen (it stays composed while closed). On desktop the open menu takes the keyboard
 *   focus, see [DrawerKeyboard].
 */
@Composable
fun ReadingDrawerContent(
    state: DrawerMenuState,
    icon: @Composable (iconKey: String) -> Painter?,
    onItemClick: (id: String) -> Unit,
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
    open: Boolean = false,
) {
    val keyboard = rememberDrawerKeyboard(state, scrollState, open)
    Column(modifier.fillMaxWidth()) {
        Column(
            Modifier
                .weight(1f)
                .then(keyboard?.menuModifier ?: Modifier)
                .platformScrollbar(scrollState, pageKeysWithoutFocus = open)
                .then(keyboard?.focusModifier(open) ?: Modifier)
                .verticalScroll(scrollState)
        ) {
            ReadingDrawerHeader(appName = state.appName, logo = icon("ic_logo"))
            state.groups.forEachIndexed { index, group ->
                val title = group.title
                if (title != null) {
                    // Classic's NavigationView inserts a separator before every subheader that is
                    // not the first item (NavigationMenuPresenter), with 8dp above it -- three
                    // lines in main_bible_drawer_menu.xml: Administration, Information, Contact.
                    // `index > 0` is the whole rule: DrawerMenu.build already drops groups left
                    // with no visible rows, so this can never strand a divider above nothing.
                    if (index > 0) {
                        Spacer(Modifier.height(DrawerGroupHeadingSpacing))
                        HorizontalDivider()
                    }
                    // Classic subheaders are full listPreferredItemHeightSmall (48dp) rows with
                    // 16dp horizontal padding and Body2 (14sp Medium); M3's titleSmall is already
                    // 14sp Medium, so only the row box changes.
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = DrawerRowHeight)
                            .padding(horizontal = DrawerRowHorizontalPadding),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else if (index > 0) {
                    Spacer(Modifier.height(DrawerGroupSpacing))
                }
                for (item in group.items) {
                    DrawerRow(
                        label = item.label,
                        icon = icon(item.iconKey),
                        enabled = item.enabled,
                        onClick = { onItemClick(item.id) },
                        modifier = keyboard?.itemModifier(item.id, open) ?: Modifier,
                    )
                }
            }
        }
        HorizontalDivider(Modifier.padding(top = 8.dp))
        Text(
            text = state.versionText,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
        )
    }
}

/**
 * One drawer row at classic `NavigationView` scale: 48dp tall, 16dp horizontal padding, 24dp icon,
 * 16dp icon→label gap — versus M3 `NavigationDrawerItem`'s 56dp plus an extra `ItemPadding`, which
 * read as too roomy next to classic (A/B feedback batch 1, F6). Disabled rows keep the 0.38 alpha
 * the previous `NavigationDrawerItemDefaults`-based colours used.
 *
 * Every real drawer row resolves an [icon] in production (`DrawerMenuStateBuilder`'s static table
 * gives every entry an `iconKey`, and `ComposeReadingViewHostTest.drawerIconResIdsCoverEveryBuilderIconKey`
 * guards that the host's lookup table resolves all of them) — a `null` [icon] only occurs in
 * `ReadingDrawerGoldenTest`'s icon-free captures, where it applies uniformly to every row, so there is
 * no icon/no-icon misalignment to guard against here (unlike [ReadingOverflowMenuRows], which mixes
 * icon-less dynamic rows into the same list as iconed static ones and must reserve a shared slot).
 */
@Composable
private fun DrawerRow(
    label: String,
    icon: Painter?,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val grow = LocalDrawerRowsGrowWithText.current
    val contentColor =
        if (enabled) MaterialTheme.colorScheme.onSurface
        else LocalAbColors.current.monoDisabled
    Row(
        modifier = modifier
            .fillMaxWidth()
            // R3: iOS only (Dynamic Type): a minimum, not a fixed height, so the row grows instead of clipping its
            // label. Android keeps the classic fixed 48dp single-line row (no golden drift).
            .then(if (grow) Modifier.heightIn(min = DrawerRowHeight) else Modifier.height(DrawerRowHeight))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = DrawerRowHorizontalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(painter = icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(DrawerIconSize))
            Spacer(Modifier.width(DrawerIconLabelGap))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = contentColor,
            maxLines = if (grow) Int.MAX_VALUE else 1,
        )
    }
}

/**
 * The drawer header: logo + app name, mirroring `nav_header_main.xml`.
 *
 * [logo] is rendered with [Image], not `Icon`: classic `nav_header_main.xml` shows the app logo in
 * an untinted `ImageView`, and `res/drawable/ic_logo.xml` is a five-colour vector (`#4d4c4c`,
 * `#7b4639`, `#FEBA2A`, `#d97e35`, `#df983b`). `Icon` would flatten it to a single tint colour — a
 * real visual regression outside MONOCHROME. Pure MONOCHROME deliberately tints the logo to ink.
 * The logo uses [Image] while the single-colour 24dp [DrawerRow] glyphs
 * below keep using `Icon`, tinted to match each row's label colour (including the disabled 0.38-alpha
 * treatment).
 *
 * The block reproduces `nav_header_main.xml`'s proportions exactly: [DrawerHeaderMinHeight] (100dp)
 * mirrors its `minHeight`, [DrawerHeaderTopPadding] (24dp) its `marginTop`, and the label is styled
 * 18sp bold to match its `android:textStyle="bold"` 18sp label. A/B round 6 finding 2: the maintainer
 * compared this header against classic's and found classic's roomier block (~124dp) the prettier of
 * the two; the port previously used `padding(top = 12, bottom = 4)` with no minimum height and
 * `titleMedium` (16sp Medium), which came out to only ~64dp.
 */
@Composable
fun ReadingDrawerHeader(appName: String, logo: Painter?) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
        // Order matters: padding OUTSIDE heightIn. Compose nests a modifier chain outer→inner
        // left-to-right, so with heightIn outer (as originally written here) the 24dp top padding
        // would be applied INSIDE the 100dp minimum -- i.e. absorbed into it -- yielding a 100dp
        // total block, not the 124dp classic's nav_header_main.xml produces (there, marginTop sits
        // outside the view's own minHeight box and is additive). With padding outer and heightIn
        // inner, the content box is independently forced to >=100dp and the 24dp is added on top of
        // that, giving >=124dp total, matching classic.
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = DrawerRowHorizontalPadding, end = DrawerRowHorizontalPadding, top = DrawerHeaderTopPadding)
            .heightIn(min = DrawerHeaderMinHeight),
    ) {
        if (logo != null) {
            Image(
                painter = logo, contentDescription = null, modifier = Modifier.size(48.dp),
                colorFilter = if (isPureMonochrome()) ColorFilter.tint(MaterialTheme.colorScheme.onSurface) else null,
            )
            Spacer(Modifier.size(12.dp))
        }
        Text(
            text = appName,
            style = MaterialTheme.typography.titleMedium.copy(
                fontSize = 18.sp,
                lineHeight = 24.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
