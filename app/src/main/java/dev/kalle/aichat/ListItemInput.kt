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

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ListItemBackspace(backspace: () -> Boolean, content: @Composable () -> Unit) {
    val currentBackspace by rememberUpdatedState(backspace)
    val interceptor = remember {
        PlatformTextInputInterceptor { request, next ->
            next.startInputMethod(PlatformTextInputMethodRequest { info ->
                ListItemInputConnection(request.createInputConnection(info)) { currentBackspace() }
            })
        }
    }
    InterceptPlatformTextInput(interceptor, content)
}
