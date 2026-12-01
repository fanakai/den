package ai.fanak.den.core.backend

import ai.fanak.den.core.device.DeviceProfile
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A file of a backend pack, checked against its size and SHA-256 after the download. */
@Serializable
data class PackFile(
    val name: String,
    val url: String,
    @SerialName("size_bytes") val sizeBytes: Long,
    val sha256: String,
)

/** What a phone needs for a pack to be of use; each unset field accepts any phone. */
@Serializable
data class PackRequirements(
    val abi: String? = null,
    @SerialName("min_api") val minApi: Int? = null,
    // For a library built for one chip generation, such as a Hexagon skel.
    val socs: Set<String>? = null,
    // A regular expression found in the GPU name, e.g. "Adreno ?[78][0-9][0-9]".
    val gpu: String? = null,
    @SerialName("open_cl") val openCl: Boolean = false,
    // The NPU vendor, as in NpuInfo.vendor.
    val npu: String? = null,
    @SerialName("cpu_features") val cpuFeatures: Set<String> = emptySet(),
) {
    fun metBy(d: DeviceProfile): Boolean =
        (abi == null || abi == d.abi) &&
            (minApi == null || d.osApi >= minApi) &&
            (socs == null || d.soc in socs) &&
            (gpu == null || d.gpu?.let { Regex(gpu).containsMatchIn(it) } == true) &&
            (!openCl || d.openCl) &&
            (npu == null || d.npu?.vendor == npu) &&
            d.cpuFeatures.containsAll(cpuFeatures)
}

/**
 * The native libraries of one backend of an engine, such as llama.cpp's OpenCL backend. They are built at one engine
 * version and load only into that version: ggml's interface between its libraries may change between commits.
 */
@Serializable
data class BackendPack(
    val id: String,
    val engine: String,
    @SerialName("engine_version") val engineVersion: String,
    val requires: PackRequirements = PackRequirements(),
    val files: List<PackFile>,
) {
    // Same files, wherever they are downloaded from.
    fun sameFiles(other: BackendPack) =
        files.map { Triple(it.name, it.sizeBytes, it.sha256) }.toSet() == other.files.map { Triple(it.name, it.sizeBytes, it.sha256) }.toSet()
}

/** The backend packs a release offers, read from a signed file. */
@Serializable
data class BackendIndex(
    val schema: Int = SCHEMA,
    val packs: List<BackendPack>,
) {
    /** The packs of [engine] at [engineVersion] that this phone can use. */
    fun forDevice(device: DeviceProfile, engine: String, engineVersion: String): List<BackendPack> =
        packs.filter { it.engine == engine && it.engineVersion == engineVersion && it.requires.metBy(device) }

    companion object {
        const val SCHEMA = 1
    }
}

data class InstallPlan(
    val install: List<BackendPack>,
    val keep: List<BackendPack>,
    val remove: List<BackendPack>,
)

/**
 * What to do with the [installed] packs of an engine at [engineVersion], given the packs the phone should have.
 * [wanted] is null when the index could not be read (offline, bad signature): the usable packs are kept as they are.
 * A pack built for another engine version is removed in every case, since it must not load.
 */
fun planInstall(installed: List<BackendPack>, wanted: List<BackendPack>?, engineVersion: String): InstallPlan {
    val (usable, stale) = installed.partition { it.engineVersion == engineVersion }
    if (wanted == null) return InstallPlan(emptyList(), usable, stale)
    val keep = usable.filter { u -> wanted.any { it.id == u.id && it.sameFiles(u) } }
    val install = wanted.filter { w -> keep.none { it.id == w.id } }
    // A pack being replaced by a new version is swapped by the install, not removed first.
    val remove = stale + usable.filter { u -> keep.none { it.id == u.id } && install.none { it.id == u.id } }
    return InstallPlan(install, keep, remove)
}
