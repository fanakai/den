package ai.fanak.den.core.backend

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class BackendInstallerTest {
    private val tmp = Files.createTempDirectory("den-backends").toFile()
    private val served = File(tmp, "served").apply { mkdirs() }
    private val installer = BackendInstaller(File(tmp, "installed"))

    private fun serve(name: String, text: String): PackFile {
        val f = File(served, name).apply { writeText(text) }
        val sha = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        return PackFile(name, f.toURI().toString(), f.length(), sha)
    }

    private fun pack(vararg files: PackFile) = BackendPack("opencl", "llamacpp", "1", files = files.toList())

    @Test
    fun anInstallIsCheckedReadOnlyAndListed() = runBlocking {
        val p = pack(serve("libggml-opencl.so", "v1"))
        installer.install(p)
        val lib = File(installer.dir("opencl"), "libggml-opencl.so")
        assertEquals("v1", lib.readText())
        assertFalse(lib.canWrite(), "Android 14 refuses a writable library")
        assertEquals(listOf(p), installer.installed())
    }

    @Test
    fun aBadFileLeavesTheInstalledVersion() = runBlocking {
        val good = pack(serve("libggml-opencl.so", "v1"))
        installer.install(good)
        val bad = pack(serve("libggml-opencl.so", "v2").copy(sha256 = "0".repeat(64)))
        assertFailsWith<IOException> { installer.install(bad) }
        assertEquals("v1", File(installer.dir("opencl"), "libggml-opencl.so").readText())
        assertEquals(listOf(good), installer.installed())
    }

    @Test
    fun anUpdateCanBeRolledBackOrCommitted() = runBlocking {
        val v1 = pack(serve("libggml-opencl.so", "v1"))
        installer.install(v1)
        val v2 = pack(serve("libggml-opencl.so", "v2"))
        installer.install(v2)
        assertEquals("v2", File(installer.dir("opencl"), "libggml-opencl.so").readText())
        // The new version did not load.
        installer.rollback("opencl")
        assertEquals(listOf(v1), installer.installed())
        installer.install(v2)
        installer.commit("opencl")
        assertEquals(listOf(v2), installer.installed())
        assertFalse(File(tmp, "installed/opencl.old").exists())
    }

    @Test
    fun aPackThatDidNotLoadIsRememberedUntilItsFilesChange() = runBlocking {
        val v1 = pack(serve("libggml-opencl.so", "v1"))
        installer.install(v1)
        installer.markFailed(v1)
        installer.rollback("opencl")
        assertTrue(installer.failed(v1))
        assertEquals(emptyList(), installer.installed())
        assertFalse(installer.failed(pack(serve("libggml-opencl.so", "v2"))))
    }

    @Test
    fun aSwapCutInTheMiddleIsFinishedOnTheNextStart() = runBlocking {
        val v1 = pack(serve("libggml-opencl.so", "v1"))
        installer.install(v1)
        // As after a crash between the two renames.
        assertTrue(installer.dir("opencl").renameTo(File(tmp, "installed/opencl.old")))
        File(tmp, "installed/opencl.staging").mkdirs()
        assertEquals(listOf(v1), installer.installed())
        assertFalse(File(tmp, "installed/opencl.staging").exists())
    }

    @Test
    fun namesThatLeaveTheFolderAreRefused() = runBlocking {
        val f = serve("libggml-opencl.so", "v1")
        assertFailsWith<IllegalArgumentException> { installer.install(pack(f.copy(name = "../libx.so"))) }
        assertFailsWith<IllegalArgumentException> { installer.install(pack(f).copy(id = "../opencl")) }
        installer.install(pack(f))
        installer.remove("opencl")
        assertEquals(emptyList(), installer.installed())
    }

    @Test
    fun theIndexMustCarryTheReleaseSignature() {
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        val release = keys.generateKeyPair()
        val other = keys.generateKeyPair()
        val body = """{"schema":1,"packs":[{"id":"opencl","engine":"llamacpp","engine_version":"1","files":[]}],"later":true}""".encodeToByteArray()
        fun sign(k: java.security.PrivateKey) = Base64.getEncoder().encodeToString(
            Signature.getInstance("SHA256withECDSA").run { initSign(k); update(body); sign() },
        )
        val pub = Base64.getEncoder().encodeToString(release.public.encoded)
        assertEquals("opencl", BackendIndexReader.parse(body, sign(release.private), pub).packs.single().id)
        assertFailsWith<SecurityException> { BackendIndexReader.parse(body, sign(other.private), pub) }
        assertFailsWith<SecurityException> { BackendIndexReader.parse(body + ' '.code.toByte(), sign(release.private), pub) }
        val newer = """{"schema":2,"packs":[]}""".encodeToByteArray()
        val sig = Base64.getEncoder().encodeToString(Signature.getInstance("SHA256withECDSA").run { initSign(release.private); update(newer); sign() })
        assertFailsWith<IOException> { BackendIndexReader.parse(newer, sig, pub) }
    }
}
