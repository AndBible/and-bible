package net.bible.sharedui.components

import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState

/**
 * Exposes an icon-only control's on/off state to accessibility services without changing its look
 * (F98: the Labels-list icons carried their state in glyph and tint only). `IconToggleButton` would do
 * the same but restyles the checked state, which moves goldens.
 */
fun Modifier.toggleStateSemantics(on: Boolean): Modifier = semantics {
    role = Role.Switch
    toggleableState = ToggleableState(on)
}

/**
 * A control that opens a menu: collapsed or expanded, and the platform's expand/collapse action, which does what a click
 * does. The actions have no label, so no extra action is offered beside the click.
 */
fun Modifier.menuButtonSemantics(expanded: Boolean, onClick: () -> Unit): Modifier = semantics {
    if (expanded) collapse { onClick(); true } else expand { onClick(); true }
}

/** The pick-one-of-several counterpart of [toggleStateSemantics] (the primary-label bookmark). */
fun Modifier.selectionStateSemantics(selected: Boolean): Modifier = semantics {
    role = Role.RadioButton
    this.selected = selected
}
