package ai.fanak.den.backend.llamacpp

import ai.fanak.den.core.backend.BackendDescriptor
import ai.fanak.den.core.backend.BackendInstaller
import ai.fanak.den.core.backend.BackendPack
import ai.fanak.den.core.backend.BackendMode
import ai.fanak.den.core.backend.Capabilities
import ai.fanak.den.core.backend.KvCache
import ai.fanak.den.core.backend.DenBackend
import ai.fanak.den.core.backend.Features
import ai.fanak.den.core.backend.GenEvent
import ai.fanak.den.core.backend.GenRequest
import ai.fanak.den.core.backend.GenStats
import ai.fanak.den.core.backend.Health
import ai.fanak.den.core.backend.LoadOptions
import ai.fanak.den.core.backend.Session
import ai.fanak.den.core.backend.SupportTier
import ai.fanak.den.core.backend.UnsupportedFeatureException
import ai.fanak.den.core.device.Accel
import ai.fanak.den.core.device.DeviceProfile
import ai.fanak.den.core.device.Platform
import ai.fanak.den.core.model.Artifact
import ai.fanak.den.core.model.ModelFormat
import android.content.Context
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Downloaded backend packs, under the app's files folder; a marker beside a pack while the engine loads it.
private const val PACKS = "den/backends/llamacpp"
private const val LOADING = ".loading"

private val ABOUT = BackendDescriptor(
    id = "llamacpp",
    name = "llama.cpp",
    version = "",
    author = "The ggml authors; Android build by Fanak Den",
    licence = "MIT",
    url = "https://github.com/ggml-org/llama.cpp",
    tier = SupportTier.CORE,
    modes = setOf(BackendMode.CHAT),
    formats = setOf(ModelFormat.GGUF),
    features = setOf(Features.GRAMMAR, Features.JSON_SCHEMA, Features.NO_REASONING),
)

class LlamaCppBackend private constructor(private val packRoot: File?) : DenBackend {
    constructor() : this(null as File?)

    /** With the backend packs downloaded for this phone (OpenCL, Hexagon), under `files/den/backends/llamacpp`. */
    constructor(context: Context) : this(File(context.filesDir, PACKS))

    override val id = "llamacpp"

    // ggml version and llama.cpp commit, e.g. "0.14.0-a1b2c3d".
    override val version by lazy { LlamaNative.version() }

    override val about get() = ABOUT

    @Volatile
    private var lastError: String? = null

    // The ggml device for each accelerator: GPU when the OpenCL backend found a device (Adreno 7xx and newer), NPU
    // when the Hexagon backend opened a session (a downloaded pack, or an APK built with den.hexagon). The CPU uses no
    // device.
    private val devices by lazy {
        val packs = packRoot?.let { usablePacks(it) }.orEmpty()
        val all = runCatching { LlamaNative.devices().map { it.split('\t') } }.getOrDefault(emptyList())
        packRoot?.let { settlePacks(it, packs, all.map { d -> d.last() }.toSet()) }
        buildMap {
            put(Accel.CPU, "none")
            all.firstOrNull { it.last() == "gpu" }?.let { put(Accel.GPU, it.first()) }
            all.firstOrNull { it.last() == "npu" }?.let { put(Accel.NPU, it.first()) }
        }
    }

    // The installed packs built for this engine version, passed to the engine. A pack whose load killed the process
    // last time (its marker is still there) goes back to its previous version first.
    private fun usablePacks(root: File): List<BackendPack> {
        val installer = BackendInstaller(root)
        root.listFiles().orEmpty().filter { it.name.endsWith(LOADING) }.forEach { marker ->
            val id = marker.name.removeSuffix(LOADING)
            runCatching {
                installer.installed().firstOrNull { it.id == id }?.let { installer.markFailed(it) }
                installer.rollback(id)
            }
            marker.delete()
        }
        val packs = installer.installed().filter { it.engine == id && it.engineVersion == version }
        packs.forEach { File(root, it.id + LOADING).writeText("") }
        LlamaNative.setPackDirs(packs.map { installer.dir(it.id).path }.toTypedArray())
        return packs
    }

    // A pack is kept when the device it adds appeared, and goes back to its previous version otherwise.
    private fun settlePacks(root: File, packs: List<BackendPack>, kinds: Set<String>) {
        val installer = BackendInstaller(root)
        for (p in packs) {
            val names = p.files.map { it.name }
            val wanted = when {
                "libggml-hexagon.so" in names -> "npu"
                "libggml-opencl.so" in names -> "gpu"
                else -> null
            }
            runCatching {
                if (wanted == null || wanted in kinds) {
                    installer.commit(p.id)
                } else {
                    installer.markFailed(p)
                    installer.rollback(p.id)
                }
            }
            File(root, p.id + LOADING).delete()
        }
    }

    override fun probe(device: DeviceProfile): Capabilities {
        if (device.platform != Platform.ANDROID || device.abi != "arm64-v8a") return Capabilities.NONE
        return Capabilities(devices.keys, setOf(ModelFormat.GGUF), ARCHITECTURES)
    }

    override suspend fun load(artifact: Artifact, opts: LoadOptions): Session {
        val device = requireNotNull(devices[opts.accel]) { "llamacpp: ${opts.accel} not supported" }
        val gpuLayers = if (opts.accel == Accel.CPU) 0 else 999
        // 0 = native picks from the cores Android allows right now; availableProcessors() ignores that.
        val threads = opts.threads ?: 0
        val handle = withContext(Dispatchers.IO) {
            try {
                LlamaNative.load(artifact.path, opts.contextLength, threads, gpuLayers, opts.mmap, opts.sequences.coerceAtLeast(1), opts.kvCache == KvCache.Q8_0, device).also { h ->
                    // Warm-up with a prompt as long as a real one: a 1-token "hi" left the first request at
                    // 3.8 tok/s prefill on the A52s, against ~75 for the next ones.
                    LlamaNative.generate(h, arrayOf("user"), arrayOf(WARMUP.encodeToByteArray()), 2, 0f, 1f, emptyArray(), false, 0, emptyArray()) { true }
                }
            } catch (e: EngineException) {
                lastError = e.message
                throw e
            }
        }
        lastError = null
        return LlamaSession(handle)
    }

    override fun health(): Health = lastError?.let { Health.Degraded(it) } ?: Health.Ok
}

private class LlamaSession(@Volatile private var handle: Long) : Session {
    // Requests hold the read lock while they generate, together; unload takes the write lock and waits for them.
    private val lock = ReentrantReadWriteLock()

    // Tool calls need the model's own chat template with tools, which this engine does not apply yet.
    override fun generate(req: GenRequest): Flow<GenEvent> =
        if (req.tools.isNotEmpty()) flow { throw UnsupportedFeatureException("tools", "llama.cpp") } else text(req)

    override suspend fun embed(texts: List<String>): List<FloatArray> = throw UnsupportedFeatureException("embeddings", "llama.cpp")

    private fun text(req: GenRequest): Flow<GenEvent> = callbackFlow {
        launch(Dispatchers.IO) {
            try {
                val s = lock.read {
                    check(handle != 0L) { "session unloaded" }
                    LlamaNative.generate(
                        handle,
                        req.messages.map { it.role.name.lowercase() }.toTypedArray(),
                        req.messages.map { it.content.encodeToByteArray() }.toTypedArray(),
                        req.maxTokens,
                        req.temperature,
                        req.topP,
                        req.stop.map { it.encodeToByteArray() }.toTypedArray(),
                        req.cache,
                        req.threads ?: 0,
                        arrayOf(req.grammar ?: "", req.jsonSchema ?: "", if (req.reasoning == false) "off" else "").map { it.encodeToByteArray() }.toTypedArray(),
                    ) { utf8 ->
                        trySendBlocking(GenEvent.Text(utf8.decodeToString())).isSuccess && isActive
                    }
                }
                send(GenEvent.Done(GenStats.of(s)))
                close()
            } catch (e: Throwable) {
                close(e)
            }
        }
        awaitClose()
    }

    override fun fork(): Session? = lock.read {
        if (handle == 0L) return null
        runCatching { LlamaSession(LlamaNative.fork(handle)) }.getOrNull()
    }

    override fun unload() = lock.write {
        if (handle != 0L) {
            LlamaNative.free(handle)
            handle = 0L
        }
    }
}

private const val WARMUP =
    "The fennec fox lives in the Sahara and digs dens in the sand to escape the heat of the day. " +
        "It hunts at night for insects, small rodents and birds, and gets most of its water from food."
