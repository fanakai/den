package ai.fanak.den.app

import ai.fanak.den.core.backend.BackendIndexReader
import ai.fanak.den.core.backend.BackendInstaller
import ai.fanak.den.core.backend.planInstall
import ai.fanak.den.core.device.DeviceProfile
import android.content.Context
import android.util.Log
import java.io.File

/**
 * Downloads the llama.cpp backend packs this phone can use (OpenCL for an Adreno 7xx or 8xx, the Hexagon skel of its
 * chip) from the signed index of the release, and removes those it no longer needs. Builds without an index URL
 * (den.backendIndex) keep every backend in the APK and download none.
 *
 * ggml loads its backends once per process, so a new pack is used from the next start of the engine.
 */
internal object BackendUpdates {
    private const val ENGINE = "llamacpp"

    @Volatile
    var status: String = "not checked"
        private set

    fun root(c: Context) = File(c.filesDir, "den/backends/$ENGINE")

    fun installed(c: Context) = BackendInstaller(root(c)).installed()

    suspend fun run(c: Context, device: DeviceProfile, engineVersion: String) {
        val url = BuildConfig.BACKEND_INDEX
        if (url.isEmpty()) {
            status = "backends come with the app"
            return
        }
        val installer = BackendInstaller(root(c))
        val before = installer.installed()
        val wanted = try {
            // A version that did not load here is not fetched again: the installed one, if any, stays instead.
            BackendIndexReader.fetch(url, BuildConfig.BACKEND_KEY).forDevice(device, ENGINE, engineVersion)
                .mapNotNull { p -> if (installer.failed(p)) before.firstOrNull { it.id == p.id } else p }
        } catch (e: Exception) {
            Log.w(TAG, "backend index: ${e.message}")
            null
        }
        val plan = planInstall(before, wanted, engineVersion)
        plan.remove.forEach { installer.remove(it.id) }
        val failed = mutableListOf<String>()
        for (p in plan.install) {
            try {
                installer.install(p)
                Log.i(TAG, "backend ${p.id} installed, ${p.files.sumOf { it.sizeBytes } shr 10} KB")
            } catch (e: Exception) {
                failed += "${p.id}: ${e.message}"
                Log.w(TAG, "backend ${p.id}: ${e.message}")
            }
        }
        status = buildString {
            append(if (wanted == null) "index not read; " else "")
            append("installed ${installer.installed().joinToString { it.id }.ifEmpty { "none" }}")
            if (plan.install.isNotEmpty()) append(" (new ones load after a restart of Den)")
            if (failed.isNotEmpty()) append("; failed ${failed.joinToString()}")
        }
        Log.i(TAG, "backends for $engineVersion: $status")
    }

    private const val TAG = "DenService"
}
