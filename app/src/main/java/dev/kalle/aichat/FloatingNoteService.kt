package dev.kalle.aichat

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.provider.Settings
import android.view.*
import android.view.WindowManager.LayoutParams as Params
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalFocusManager
import androidx.lifecycle.*
import androidx.savedstate.*
import kotlin.math.roundToInt

/** Only a live editor can open a window. No second database writer, restart or saved copy. */
class FloatingNoteService : Service(), SavedStateRegistryOwner {
    companion object {
        private const val CHANNEL = "floating_note"
        private var owner: NotesController? = null
        internal var visible by mutableStateOf(false)
            private set
        internal var failure by mutableStateOf<String?>(null)

        internal fun open(context: Activity, controller: NotesController) {
            if (owner != null) return
            owner = controller
            try {
                context.startForegroundService(Intent(context, FloatingNoteService::class.java)
                    .putExtra("editorTask", context.taskId))
            } catch (e: RuntimeException) {
                owner = null
                failure = e.message ?: "Couldn’t open floating note".ui()
            }
        }

        internal fun close(context: Context, controller: NotesController) {
            if (owner === controller) {
                owner = null
                context.stopService(Intent(context, FloatingNoteService::class.java))
            }
        }
    }

    private val registry = SavedStateRegistryController.create(this)
    override val savedStateRegistry get() = registry.savedStateRegistry
    override val lifecycle = LifecycleRegistry(this)
    private var window: NoteWindow? = null

    override fun onBind(intent: Intent?) = null
    override fun onCreate() {
        super.onCreate()
        registry.performRestore(null)
        lifecycle.currentState = Lifecycle.State.CREATED
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val controller = owner
        if (intent?.action == "close" || controller == null) {
            stopSelf()
        } else if (window == null) {
            try {
                startForeground(23, notification())
                check(Settings.canDrawOverlays(this)) { "Display over other apps".ui() }
                val context = if (Build.VERSION.SDK_INT >= 30) {
                    val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
                    createDisplayContext(display).createWindowContext(Params.TYPE_APPLICATION_OVERLAY, null)
                } else this
                lifecycle.currentState = Lifecycle.State.RESUMED
                window = NoteWindow(context, this, controller, intent?.getIntExtra("editorTask", -1) ?: -1)
                window?.show()
                visible = true
            } catch (e: RuntimeException) {
                failure = e.message ?: "Couldn’t open floating note".ui()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val title = "Floating note".ui()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, title, NotificationManager.IMPORTANCE_LOW)
        )
        val close = PendingIntent.getService(this, 0, Intent(this, javaClass).setAction("close"),
            PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_note)
            .setContentTitle(title).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Close".ui(), close).build()).build()
    }

    override fun onConfigurationChanged(config: Configuration) {
        super.onConfigurationChanged(config)
        window?.fit()
    }

    override fun onDestroy() {
        visible = false
        owner = null
        window?.remove()
        lifecycle.currentState = Lifecycle.State.DESTROYED
        super.onDestroy()
    }
}

private class NoteWindow(context: Context, private val service: FloatingNoteService,
                         private val controller: NotesController, private val editorTask: Int) : FrameLayout(context) {
    private val manager = context.getSystemService(WindowManager::class.java)
    private val params = Params(
        0, 0, Params.TYPE_APPLICATION_OVERLAY,
        Params.FLAG_NOT_TOUCH_MODAL or Params.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        title = "Floating note"
        softInputMode = Params.SOFT_INPUT_ADJUST_RESIZE
    }
    private var editing = false
    private var clearEditor: (() -> Unit)? = null
    private val frame = Rect()
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private var preferredWidth = dp(308)
    private var preferredHeight = dp(140)

    // Resume the owning task without replaying either launcher intent. MainActivity.onStart
    // closes the overlay only once the editor is back, even if Android denies the launch.
    @Suppress("DEPRECATION")
    private fun returnToEditor() {
        try {
            service.getSystemService(ActivityManager::class.java).appTasks
                .firstOrNull { it.taskInfo.id == editorTask }?.moveToFront()
        } catch (_: RuntimeException) {
            // A removed task or restricted background launch must leave the note editable.
        }
    }

    fun show() {
        setViewTreeLifecycleOwner(service)
        setViewTreeSavedStateRegistryOwner(service)
        addView(ComposeView(context).apply {
            setContent {
                val focus = LocalFocusManager.current
                SideEffect { clearEditor = { focus.clearFocus(force = true) } }
                LocalizedInterface {
                    SirKnoteTheme {
                        FloatingNote(controller, ::requestInput, ::move, ::resize, ::returnToEditor, service::stopSelf)
                    }
                }
            }
        })
        params.x = dp(12)
        params.y = dp(6)
        fit()
        manager.addView(this, params)
        viewTreeObserver.addOnGlobalLayoutListener { fit() }
        if (Build.VERSION.SDK_INT >= 33) {
            findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT
            ) { setEditing(false) }
        }
    }

    fun fit() {
        val metrics = resources.displayMetrics
        frame.set(0, 0, metrics.widthPixels, metrics.heightPixels)
        if (isAttachedToWindow) getWindowVisibleDisplayFrame(frame)
        val width = frame.width().coerceAtLeast(1)
        val height = frame.height().coerceAtLeast(1)
        val w = preferredWidth.coerceAtMost(width)
        val h = preferredHeight.coerceAtMost(height)
        val left = params.x.coerceIn(0, width - w)
        val top = params.y.coerceIn(0, height - h)
        if (params.width == w && params.height == h && params.x == left && params.y == top) return
        params.width = w
        params.height = h
        params.x = left
        params.y = top
        applyLayout()
    }

    private fun move(dx: Float, dy: Float) {
        params.x = (params.x + dx).roundToInt().coerceIn(0, (frame.width() - params.width).coerceAtLeast(0))
        params.y = (params.y + dy).roundToInt().coerceIn(0, (frame.height() - params.height).coerceAtLeast(0))
        applyLayout()
    }

    private fun resize(dx: Float, dy: Float) {
        preferredWidth = (params.width + dx).roundToInt().coerceIn(dp(222), frame.width().coerceAtLeast(dp(222)))
        preferredHeight = (params.height + dy).roundToInt().coerceIn(dp(84), frame.height().coerceAtLeast(dp(84)))
        fit()
    }

    private fun applyLayout() {
        if (isAttachedToWindow) manager.updateViewLayout(this, params)
    }

    private fun setEditing(active: Boolean) {
        if (editing == active || !isAttachedToWindow) return
        if (!active) {
            // Hardware-key navigation can synchronously assign another field
            // while clearFocus runs. Keep the old state until that callback
            // finishes so it cannot re-enable editing under NOT_FOCUSABLE.
            clearEditor?.invoke()
            context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
        }
        editing = active
        params.flags = Params.FLAG_NOT_TOUCH_MODAL or
            if (active) Params.FLAG_WATCH_OUTSIDE_TOUCH else Params.FLAG_NOT_FOCUSABLE
        applyLayout()
    }

    private fun requestInput() {
        setEditing(true)
        if (hasWindowFocus()) post {
            if (editing && hasWindowFocus()) findFocus()?.let {
                context.getSystemService(InputMethodManager::class.java).showSoftInput(it, 0)
            }
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus && editing) requestInput()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            setEditing(false)
            return false
        }
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (event.action == KeyEvent.ACTION_UP) setEditing(false)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    fun remove() {
        setEditing(false)
        if (parent != null) manager.removeViewImmediate(this)
    }
}
