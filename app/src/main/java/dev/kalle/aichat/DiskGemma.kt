package dev.kalle.aichat

import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File
import java.security.MessageDigest

internal object PrefixNative {
    init { System.loadLibrary("aichat_prefix") }
    external fun open(fd: Int, size: Long, end: Long, small: Boolean, weights: ByteArray? = null): Long
    external fun bind(handle: Long, task: Int, graphBytes: Long, adapterBytes: Int, indexBytes: Int)
    external fun close(handle: Long)
    external fun encode(handle: Long, data: ByteArray): IntArray
    external fun prepare(handle: Long, tokens: IntArray, stop: GgufStream): ByteArray
    external fun generate(handle: Long, cache: ByteArray, remaining: IntArray, limit: Int, mtp: Boolean, callback: GgufStream): DoubleArray
}

// Offsets and tensor layouts are export-specific. A filename is only a UI hint.
// Verify the entire bundle on the same descriptor that the native graph maps.
private data class BundleLayout(val name: String, val size: Long, val hash: String, val small: Boolean, val end: Long)
private val layouts = buildList {
    for (p in specialistPackages) add(BundleLayout(p.name, p.size, p.sha, p.small, p.textEnd))
    for (model in modelCatalog.filter { it.id == "e2b-lite" || it.id == "e4b-lite" }) {
        val small = model.id == "e2b-lite"
        add(BundleLayout(model.filename, model.size, model.sha256, small, if (small) 2543805296 else 3614377584))
    }
    add(BundleLayout("e2b-control.litertlm", 2866561024, "180239b543899327737978639c9dfd347759b99f62d50cb8886cad5f46056cb7", true, 2822218608))
    add(BundleLayout(NOTES_ASSISTANT_E2B, 2866561024, "69067a9056b5b7338eabd3a1676f879b2db4198d8702b0c78bbfe2e4ea88ec40", true, 2822218608))
    add(BundleLayout(NOTES_ASSISTANT_E4B, 3953131520, "d716e86c537be481b0e17bb5ba3d462eae588aab4fcd77e75b061b231cd7fa2d", false, 3907978864))
    add(BundleLayout("willys-v2-trained-mtp.litertlm", 3953131520, "0a044fb735d4c29026de9e39b24946ec7d229fc451c9ef964fe98c8800d2fe71", false, 3907978864))
    add(BundleLayout("willys-v2-stock-mtp.litertlm", 3953131520, "f4f871c3adf75f8486826b210dbf2f1b12926e293ff81b3a83d9db1eea3b5571", false, 3907978864))
}
internal val ModelFile.prefixCandidate get() = !gguf && layouts.any { it.name.equals(name, true) }
internal fun supportsDiskMtp(name: String) = specialistPackage(name) != null ||
    modelCatalog.any { it.id in setOf("e2b-lite", "e4b-lite") && it.filename.equals(name, true) }
internal val ModelFile.prefixId get() = uri.toString().encodeToByteArray().prefixDigest().hexDigest()
internal fun Context.prefixFolder(model: ModelFile) = File(cacheDir, "gemma-prefix/${model.prefixId}")

internal class DiskGemma private constructor(private val handle: Long, private val store: PrefixStore, private val stride: Int,
                                        private val pack: SpecialistPackage? = null) : Loaded {
    internal var sortingMtp = false
        private set
    var lastRounds = 0
        private set
    var lastAccepted = 0
        private set
    var lastSource = ""
        private set

    companion object {
        fun open(context: Context, model: ModelFile, stop: StopRequest): DiskGemma {
            val fd = checkNotNull(context.contentResolver.openFileDescriptor(model.uri, "r"))
            return ParcelFileDescriptor.AutoCloseInputStream(fd).use { stream ->
                val candidates = layouts.filter { it.size == fd.statSize && it.name.equals(model.name, true) }
                require(candidates.isNotEmpty()) { "Unknown Gemma bundle size" }
                val memory = android.app.ActivityManager.MemoryInfo()
                checkNotNull(context.getSystemService(android.app.ActivityManager::class.java)).getMemoryInfo(memory)
                // On phones, allow the OS to reclaim packed weights instead of pinning
                // the entire packed model alongside the KV inputs, outputs and verifier.
                val folder = context.prefixFolder(model)
                val small = candidates.first().small
                val backing = context.cacheDir.usableSpace > (6L shl 30) && (folder.isDirectory || folder.mkdirs())
                val reserveMiB = when {
                    backing -> if (small) 960L else 1728L
                    small -> 3072L
                    else -> 6144L
                }
                check(!memory.lowMemory && memory.availMem > (reserveMiB shl 20) + memory.threshold) {
                    "Not enough free memory for the prompt cache."
                }
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(1024 * 1024)
                while (true) {
                    stop.check()
                    val n = stream.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
                val hash = digest.digest().hexDigest()
                val layout = requireNotNull(candidates.singleOrNull {
                    specialistPackage(it.name)?.acceptsHash(hash) ?: (it.hash == hash)
                }) { "Unknown Gemma bundle" }
                val abi = Build.SUPPORTED_ABIS.first()
                val store = PrefixStore(folder, "litert-2.4.2/$abi/$hash")
                val weights = if (backing) File(folder, "2.4.2-$abi-$hash.xnn").absolutePath.encodeToByteArray() else null
                stop.check()
                DiskGemma(PrefixNative.open(fd.fd, layout.size, layout.end, layout.small, weights), store, if (layout.small) 9216 else 28672, specialistPackage(model.name)).also {
                    it.sortingMtp = model.mtp && supportsDiskMtp(model.name)
                }
            }
        }
    }

    private fun encode(text: String) = PrefixNative.encode(handle, text.encodeToByteArray())
    private fun prefix(system: String) = "<|turn>system\n${system.trim()}<turn|>\n<|turn>user\n"
    private fun activate(mode: PromptMode, system: String): Specialist? {
        val bundle = pack ?: return null
        val task = requireNotNull(Specialist.select(mode, system)) { "Use standard engine for this prompt." }
        PrefixNative.bind(handle, task.slot, bundle.graphBytes, bundle.adapterBytes, bundle.indexBytes)
        return task
    }

    private fun snapshot(slot: String, ids: IntArray, stop: StopRequest, source: (String) -> Unit): ByteArray {
        stop.check()
        val start = System.nanoTime()
        return store.get(slot, ids, ids.size * stride, {
            lastSource = it
            source(it)
            Log.d("AIChatCache", "KV $slot $it tokens=${ids.size} bytes=${ids.size * stride} ms=${(System.nanoTime() - start) / 1e6}")
        }) {
            PrefixNative.prepare(handle, ids, GgufStream(stop) {}).also { stop.check() }
        }
    }

    override suspend fun warm(mode: PromptMode, system: String, stop: StopRequest) {
        snapshot(activate(mode, system)?.name ?: mode.name, intArrayOf(2) + encode(prefix(system)), stop) {}
    }

    override suspend fun run(history: List<PairText>, question: String, mode: PromptMode, system: String,
                             stop: StopRequest, grammar: String?, output: (String) -> Unit): Rates {
        require(history.isEmpty() && grammar == null)
        return runPrefix(question, mode, system, system.length, stop, output)
    }

    fun runPrefix(question: String, mode: PromptMode, system: String, promptEnd: Int, stop: StopRequest,
                  output: (String) -> Unit): Rates {
        require(system.isNotBlank() && promptEnd in 1..system.length)
        val start = System.nanoTime()
        val candidate = if (promptEnd == system.length) prefix(system)
            else "<|turn>system\n" + system.take(promptEnd).trimStart()
        val tokens = encode(candidate)
        val full = encode(prefix(system) + "${question.trim()}<turn|>\n<|turn>model\n")
        // A newline or space at the boundary can merge with the next token.
        // Only reuse tokens known to be wholly before the dynamic content.
        var cut = 0
        while (cut < minOf(tokens.size, full.size) && tokens[cut] == full[cut]) cut++
        require(cut > 0 && cut < full.size)
        // Long catalogs can reuse a bounded initial segment, too.
        cut = minOf(cut, (32 * 1024 * 1024) / stride - 1)
        val ids = intArrayOf(2) + tokens.copyOf(cut)
        val user = full.copyOfRange(cut, full.size)
        val task = activate(mode, system)
        val limit = task?.limit ?: minOf(mode.limit, 1024)
        require(ids.size + user.size + limit <= 4096) { "Use standard context" }
        var input = user.size
        val state = snapshot(task?.name ?: mode.name, ids, stop) { if (it != "RAM" && it != "disk") input += ids.size }
        // Both callers consume complete results. Keep partial output private until a
        // request succeeds so fallback can safely use the normal limits and template.
        var answer = ""
        val speculate = sortingMtp && mode == PromptMode.SORT && task != Specialist.REPAIR
        fun decode(mtp: Boolean) = PrefixNative.generate(handle, state, user, limit, mtp,
            GgufStream(stop) { answer = it })
        val metrics = try { decode(speculate) } catch (e: IllegalStateException) {
            stop.check()
            if (!speculate) throw e
            // Retry from the immutable prefix. Never publish speculative or partial text.
            Log.w("AIChatCache", "Disk MTP failed, retrying greedy", e)
            sortingMtp = false
            answer = ""
            decode(false)
        }
        val (count, seconds) = metrics
        lastRounds = metrics[2].toInt()
        lastAccepted = metrics[3].toInt()
        Log.d("AIChatCache", "KV decode rounds=$lastRounds accepted=$lastAccepted")
        stop.check()
        check(count < limit || task != null || limit == mode.limit) { "Use standard output limit" }
        check(answer.isNotBlank() || mode == PromptMode.SORT) { "Empty Gemma reply" }
        output(answer)
        val prefill = (System.nanoTime() - start) / 1e9 - seconds
        return Rates((input / prefill).validRate(), (count / seconds).validRate(), input, count.toInt(), count >= limit)
    }

    override val idleCache get() = store.idleCache
    fun discardSnapshots() = store.close(discard = true)
    override fun close() {
        try { store.close() } finally { PrefixNative.close(handle) }
    }
}
