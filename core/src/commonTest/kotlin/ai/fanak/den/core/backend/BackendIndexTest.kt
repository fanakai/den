package ai.fanak.den.core.backend

import ai.fanak.den.core.device.DeviceProfile
import ai.fanak.den.core.device.NpuInfo
import ai.fanak.den.core.device.Platform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BackendIndexTest {
    private val v = "1.1.1-074f1f3f7"

    private fun phone(soc: String, gpu: String, openCl: Boolean, hexagon: Boolean) = DeviceProfile(
        Platform.ANDROID, 35, soc, "snapdragon", "arm64-v8a", 8000, 4000, gpu,
        if (hexagon) NpuInfo("qualcomm-hexagon") else null, openCl = openCl, cpuFeatures = setOf("dotprod", "fp16"),
    )

    // As the phones report them.
    private val s25 = phone("SM8750", "Adreno830v2", openCl = true, hexagon = true)
    private val a52s = phone("SM7325", "Adreno642Lv1", openCl = true, hexagon = true)

    private fun file(name: String, sha: String = "a".repeat(64)) = PackFile(name, "https://example.com/$name", 100, sha)

    private val opencl = BackendPack("opencl", "llamacpp", v, PackRequirements(abi = "arm64-v8a", gpu = "Adreno ?[78][0-9][0-9]", openCl = true), listOf(file("libggml-opencl.so")))
    private val hexagonV79 = BackendPack(
        "hexagon-v79", "llamacpp", v, PackRequirements(socs = setOf("SM8750"), npu = "qualcomm-hexagon"),
        listOf(file("libggml-hexagon.so"), file("libggml-htp-v79.so")),
    )
    private val index = BackendIndex(packs = listOf(opencl, hexagonV79, opencl.copy(engineVersion = "1.1.0-0000000")))

    @Test
    fun eachPhoneGetsOnlyWhatItCanUse() {
        assertEquals(listOf("opencl", "hexagon-v79"), index.forDevice(s25, "llamacpp", v).map { it.id })
        // Adreno 6xx and a Hexagon without a skel in the index: nothing to download.
        assertEquals(emptyList(), index.forDevice(a52s, "llamacpp", v))
        // Another engine, or another version of it, gets none of them.
        assertEquals(emptyList(), index.forDevice(s25, "litertlm", v))
        assertEquals(1, index.forDevice(s25, "llamacpp", "1.1.0-0000000").size)
    }

    @Test
    fun requirementsCheckEachField() {
        val r = PackRequirements(minApi = 34, cpuFeatures = setOf("i8mm"))
        assertTrue(!r.metBy(s25), "the S25 profile here has no i8mm")
        assertTrue(r.copy(cpuFeatures = emptySet()).metBy(s25))
        assertTrue(!r.copy(cpuFeatures = emptySet(), minApi = 36).metBy(s25))
        assertTrue(!PackRequirements(openCl = true).metBy(s25.copy(openCl = false)))
        assertTrue(!PackRequirements(gpu = "Adreno").metBy(s25.copy(gpu = null)))
        assertTrue(!PackRequirements(abi = "armeabi-v7a").metBy(s25))
    }

    @Test
    fun theInstallPlanKeepsReplacesAndRemoves() {
        // First run: everything to install.
        assertEquals(InstallPlan(listOf(opencl, hexagonV79), emptyList(), emptyList()), planInstall(emptyList(), listOf(opencl, hexagonV79), v))
        // Same files: kept, even from another URL.
        val moved = opencl.copy(files = listOf(file("libggml-opencl.so").copy(url = "https://mirror.example.com/x")))
        assertEquals(InstallPlan(emptyList(), listOf(opencl), emptyList()), planInstall(listOf(opencl), listOf(moved), v))
        // New files under the same id: installed over the old ones, not removed first.
        val newer = opencl.copy(files = listOf(file("libggml-opencl.so", "b".repeat(64))))
        assertEquals(InstallPlan(listOf(newer), emptyList(), emptyList()), planInstall(listOf(opencl), listOf(newer), v))
        // No longer offered for this phone: removed.
        assertEquals(InstallPlan(emptyList(), listOf(opencl), listOf(hexagonV79)), planInstall(listOf(opencl, hexagonV79), listOf(opencl), v))
    }

    @Test
    fun withoutAnIndexTheUsablePacksStay() {
        val old = opencl.copy(engineVersion = "1.1.0-0000000")
        assertEquals(InstallPlan(emptyList(), listOf(hexagonV79), listOf(old)), planInstall(listOf(hexagonV79, old), null, v))
    }
}
