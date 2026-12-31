package dev.count.ledger.ui

import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.delete
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.text.TextRange
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.reflect.KProperty
import kotlinx.coroutines.flow.drop

// Only the current draft belongs in saved instance state, never the undo history.
private val DraftSaver = Saver<TextFieldState, String>(
    save = { it.text.toString() },
    restore = { TextFieldState(it) },
)

@Composable
internal fun rememberDraftText(vararg keys: Any?, initial: () -> String = { "" }): TextFieldState =
    rememberSaveable(*keys, saver = DraftSaver) { TextFieldState(initial()) }

// Existing form validators and click handlers read the live editor, including the last keystroke.
internal operator fun TextFieldState.getValue(owner: Any?, property: KProperty<*>): String =
    text.toString()

internal operator fun TextFieldState.setValue(owner: Any?, property: KProperty<*>, value: String) {
    resetText(value)
}

internal fun TextFieldState.resetText(value: String) {
    if (!text.contentEquals(value)) setTextAndPlaceCursorAtEnd(value)
    undoState.clearHistory()
}

internal fun TextFieldState.clearAndForget() {
    resetText("")
}

/** Observe edits only for feedback. Saving never depends on a collector running. */
@Composable
internal fun OnTextChanged(state: TextFieldState, onChange: () -> Unit) {
    val latest by rememberUpdatedState(onChange)
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }.drop(1).collect { latest() }
    }
}

// Match take(limit) on the whole edit, including a paste in the middle of existing text.
internal fun keepTextPrefix(limit: Int) = InputTransformation {
    if (length > limit) {
        val cut = if (asCharSequence()[limit - 1].isHighSurrogate()) limit - 1 else limit
        delete(cut, length)
    }
}

internal val CardTailInput = InputTransformation {
    val input = asCharSequence().toString()
    val cleaned = BankCardTailNameHelper.sanitizeTail4Input(input)
    if (cleaned != input) {
        fun offset(at: Int) = BankCardTailNameHelper.sanitizeTail4Input(input.take(at)).length
        val cursor = TextRange(offset(selection.start), offset(selection.end))
        replace(0, length, cleaned)
        selection = cursor
    }
}

// A manual note must survive both a late draft update and a switch between receipt types.
@Composable
internal fun rememberNoteOrigin(
    field: TextFieldState,
    generated: MutableState<String?>,
): State<Boolean> {
    val automatic = remember(field, generated) {
        derivedStateOf { generated.value?.contentEquals(field.text) == true }
    }
    if (!automatic.value && generated.value != null) {
        SideEffect { if (!automatic.value) generated.value = null }
    }
    return automatic
}

@Composable
internal fun countTextFieldColors() = TextFieldDefaults.textFieldColors(
    labelColor = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.78f),
)
