package ai.fanak.den.core.backend

import ai.fanak.den.core.model.DEN_USER_AGENT
import java.io.File
import java.io.IOException
import java.net.URL
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * Backend packs of one engine on disk, one folder per pack: `<root>/<id>/` with its libraries and `pack.json`.
 *
 * An install downloads into `<id>.staging`, checks each file and makes it read-only (Android 14 and later refuse to
 * load a writable library), then swaps: `<id>` becomes `<id>.old` and the staging folder becomes `<id>`. The old
 * version stays until [commit] after a successful load, or comes back with [rollback].
 */
class BackendInstaller(private val root: File) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    fun dir(id: String) = File(root, id)

    /** The installed packs, after finishing a swap that a crash cut in the middle. */
    fun installed(): List<BackendPack> {
        recover()
        return root.listFiles().orEmpty()
            .filter { it.isDirectory && '.' !in it.name }
            .mapNotNull { d -> runCatching { json.decodeFromString<BackendPack>(File(d, MANIFEST).readText()) }.getOrNull() }
    }

    suspend fun install(pack: BackendPack, onProgress: (file: String, bytes: Long, total: Long) -> Unit = { _, _, _ -> }) =
        withContext(Dispatchers.IO) {
            require(pack.files.all { safe(it.name) } && pack.id.isNotEmpty() && pack.id.all { it.isLetterOrDigit() || it in "_-" }) {
                "bad file name in pack ${pack.id}"
            }
            val staging = File(root, "${pack.id}.staging")
            staging.deleteTree()
            staging.mkdirs()
            for (f in pack.files) {
                currentCoroutineContext().ensureActive()
                val out = File(staging, f.name)
                download(f, out, onProgress)
                out.setReadOnly()
            }
            File(staging, MANIFEST).writeText(json.encodeToString(BackendPack.serializer(), pack))
            swap(pack.id, staging)
        }

    // The new version loaded: the old one goes.
    fun commit(id: String) = File(root, "$id.old").deleteTree()

    // The new version did not load: the old one comes back, or none when there was none.
    fun rollback(id: String) {
        val old = File(root, "$id.old")
        dir(id).deleteTree()
        if (old.isDirectory && !old.renameTo(dir(id))) throw IOException("cannot restore ${old.path}")
    }

    fun remove(id: String) {
        dir(id).deleteTree()
        File(root, "$id.old").deleteTree()
        File(root, "$id.staging").deleteTree()
    }

    // A pack that did not load on this phone is not downloaded again until the index offers other files for it.
    fun markFailed(pack: BackendPack) = File(root, "${pack.id}.failed").writeText(fingerprint(pack))

    fun failed(pack: BackendPack) = File(root, "${pack.id}.failed").let { it.isFile && it.readText() == fingerprint(pack) }

    private fun fingerprint(p: BackendPack) = p.files.sortedBy { it.name }.joinToString("\n") { "${it.name} ${it.sha256}" }

    private fun swap(id: String, staging: File) {
        val install = dir(id)
        val old = File(root, "$id.old")
        old.deleteTree()
        if (install.isDirectory && !install.renameTo(old)) throw IOException("cannot move ${install.path}")
        if (!staging.renameTo(install)) {
            if (old.isDirectory) old.renameTo(install)
            throw IOException("cannot move ${staging.path}")
        }
    }

    // A crash between the two renames leaves `<id>.old` without `<id>`: the old version comes back.
    private fun recover() {
        root.listFiles().orEmpty().filter { it.isDirectory && it.name.endsWith(".old") }.forEach { old ->
            val install = File(root, old.name.removeSuffix(".old"))
            if (!install.isDirectory) old.renameTo(install)
        }
        root.listFiles().orEmpty().filter { it.name.endsWith(".staging") }.forEach { it.deleteTree() }
    }

    private suspend fun download(f: PackFile, out: File, onProgress: (String, Long, Long) -> Unit) {
        val md = MessageDigest.getInstance("SHA-256")
        val conn = URL(f.url).openConnection().apply {
            connectTimeout = 10_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", DEN_USER_AGENT)
        }
        var done = 0L
        conn.getInputStream().use { input ->
            out.outputStream().use { o ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    if (done + n > f.sizeBytes) throw IOException("${f.name} is larger than ${f.sizeBytes} bytes")
                    o.write(buf, 0, n)
                    md.update(buf, 0, n)
                    done += n
                }
            }
        }
        onProgress(f.name, done, f.sizeBytes)
        val sha = md.digest().joinToString("") { "%02x".format(it) }
        if (done != f.sizeBytes || sha != f.sha256) {
            out.delete()
            throw IOException("checksum mismatch for ${f.name}")
        }
    }

    private fun File.deleteTree() {
        if (!exists()) return
        // Read-only files in a folder can still be deleted; the folder itself must be writable.
        walkBottomUp().forEach { it.setWritable(true); it.delete() }
    }

    private companion object {
        const val MANIFEST = "pack.json"

        // A plain file name: no folder, no "..", nothing that could leave the pack's folder.
        fun safe(name: String) = name.isNotEmpty() && name.all { it.isLetterOrDigit() || it in "._-" } && name != "." && name != ".." &&
            !name.endsWith(".old") && !name.endsWith(".staging")
    }
}

/**
 * Reads a backend index and checks its signature: `<url>` holds the JSON, `<url>.sig` an ECDSA P-256 signature over it
 * (SHA-256, DER, base64). [publicKey] is the X.509 public key in base64, built into the app.
 */
object BackendIndexReader {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun fetch(url: String, publicKey: String): BackendIndex = withContext(Dispatchers.IO) {
        val body = read(url)
        val sig = read("$url.sig").decodeToString().trim()
        parse(body, sig, publicKey)
    }

    fun parse(body: ByteArray, signature: String, publicKey: String): BackendIndex {
        if (!verify(body, signature, publicKey)) throw SecurityException("the backend index signature does not match")
        val index = json.decodeFromString<BackendIndex>(body.decodeToString())
        if (index.schema > BackendIndex.SCHEMA) throw IOException("backend index schema ${index.schema} is newer than this app")
        return index
    }

    fun verify(body: ByteArray, signature: String, publicKey: String): Boolean = runCatching {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(publicKey)))
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(key)
            update(body)
            verify(Base64.getDecoder().decode(signature))
        }
    }.getOrDefault(false)

    private fun read(url: String): ByteArray = URL(url).openConnection().run {
        connectTimeout = 10_000
        readTimeout = 30_000
        setRequestProperty("User-Agent", DEN_USER_AGENT)
        getInputStream().use { it.readBytes() }
    }
}
