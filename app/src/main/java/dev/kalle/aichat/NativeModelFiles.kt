package dev.kalle.aichat

import android.content.Context
import android.net.Uri
import android.system.Os
import android.system.OsConstants
import com.bytedance.android.bytehook.ByteHook
import java.util.concurrent.ConcurrentHashMap

/** Only registered model paths are adapted; every native open gets a fresh SAF descriptor. */
internal object NativeModelFiles {
    private data class Source(val context: Context, val uri: Uri)
    private val sources = ConcurrentHashMap<String, Source>()
    private val modules = mutableSetOf<String>()
    private var ready = false

    fun register(path: String, context: Context, uri: Uri) { sources[path] = Source(context.applicationContext, uri) }
    fun forget(path: String) { sources.remove(path) }

    @Synchronized fun prepare(module: String) {
        require(module in setOf("liblitertlm_jni.so", "libaichat.so", "liblitert-lm.so"))
        if (module in modules) return
        if (module == "liblitertlm_jni.so") Class.forName("com.google.ai.edge.litertlm.LiteRtLmJni")
        else if (module == "liblitert-lm.so") System.loadLibrary("litert-lm")
        else System.loadLibrary("aichat")
        if (!ready) {
            check(ByteHook.init(ByteHook.ConfigBuilder().setMode(ByteHook.Mode.MANUAL).build()) == 0) { "Could not start scoped model access." }
            System.loadLibrary("aichat_model_files")
            check(initialize() == 0) { "Scoped model access is unavailable." }
            ready = true
        }
        check(attach(module) == 0) { "Cannot enable model folder access for $module." }
        modules.add(module)
    }

    @JvmStatic fun openForNative(path: String): Int {
        val source = sources[path] ?: return -2
        return try {
            checkNotNull(source.context.contentResolver.openFileDescriptor(source.uri, "r")).use { fd ->
                check(fd.statSize >= 8)
                Os.lseek(fd.fileDescriptor, 0, OsConstants.SEEK_SET)
                fd.detachFd()
            }
        } catch (_: Exception) { -1 }
    }
    private external fun initialize(): Int
    private external fun attach(module: String): Int
    external fun readOpens(): Long
    external fun diagnostics(): String
}
