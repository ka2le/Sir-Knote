package dev.kalle.aichat

import android.view.KeyEvent
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest

// Phone keyboards may delete through InputConnection instead of sending a key event.
internal class ListItemInputConnection(target: InputConnection, private val backspace: () -> Boolean) :
    InputConnectionWrapper(target, false) {
    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
        if (beforeLength > 0 && afterLength == 0 && backspace()) true
        else super.deleteSurroundingText(beforeLength, afterLength)

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
        if (beforeLength > 0 && afterLength == 0 && backspace()) true
        else super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)

    override fun sendKeyEvent(event: KeyEvent): Boolean =
        if (event.keyCode == KeyEvent.KEYCODE_DEL && event.action == KeyEvent.ACTION_DOWN &&
            event.hasNoModifiers() && backspace()) true else super.sendKeyEvent(event)
}

internal class ListItemInput {
    var connection: InputConnection? = null

    // Reset Compose's edit buffer in the same IME session. Assigning a new
    // external text value instead restarts input and can discard the next key.
    fun startEmptyRow(length: Int) {
        val input = connection ?: return
        if (!input.beginBatchEdit()) return
        try {
            input.finishComposingText()
            input.setSelection(0, length)
            input.commitText("", 1)
        } finally {
            input.endBatchEdit()
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ListItemInput.Intercept(backspace: () -> Boolean, content: @Composable () -> Unit) {
    val currentBackspace by rememberUpdatedState(backspace)
    val interceptor = remember(this) {
        PlatformTextInputInterceptor { request, next ->
            try {
                next.startInputMethod(PlatformTextInputMethodRequest { info ->
                    val target = request.createInputConnection(info)
                    connection = target
                    ListItemInputConnection(target) { currentBackspace() }
                })
            } finally {
                connection = null
            }
        }
    }
    InterceptPlatformTextInput(interceptor, content)
}
