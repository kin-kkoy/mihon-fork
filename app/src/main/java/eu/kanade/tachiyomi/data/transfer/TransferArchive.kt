package eu.kanade.tachiyomi.data.transfer

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.util.zip.ZipInputStream

/**
 * The "Move to new phone" file is a zip read front to back, so its entries are in the order they're restored:
 *
 * - `manifest.json`: [TransferManifest]
 * - `backup.tachibk`: a regular full backup
 * - `extensions/<package>.apk`
 * - `covers/<n>`: custom covers, matched to their entry by [TransferManifest.covers]
 * - `storage/downloads/...` and `storage/local/...`: optional, as laid out in the storage folder
 * - `end`: only there when the file is complete
 */
internal object TransferArchive {
    const val VERSION = 1

    const val MANIFEST = "manifest.json"
    const val BACKUP = "backup.tachibk"
    const val EXTENSIONS = "extensions/"
    const val COVERS = "covers/"
    const val DOWNLOADS = "storage/downloads/"
    const val LOCAL = "storage/local/"
    const val END = "end"

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(manifest: TransferManifest): ByteArray = json.encodeToString(manifest).encodeToByteArray()

    /** Reads the manifest, which has to be the next entry. */
    fun readManifest(zip: ZipInputStream): TransferManifest {
        if (zip.nextEntry?.name != MANIFEST) throw IOException("This isn't a \"Move to new phone\" file")
        val manifest = json.decodeFromString<TransferManifest>(zip.readBytes().decodeToString())
        if (manifest.version > VERSION) throw IOException("This file is from a newer version. Update the app first")
        return manifest
    }

    /** Splits a path from the archive, refusing any that would lead out of the folder it's extracted to. */
    fun splitPath(path: String): List<String> {
        val parts = path.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) {
            throw IOException("Invalid path: $path")
        }
        return parts
    }
}

@Serializable
data class TransferManifest(
    val version: Int = TransferArchive.VERSION,
    val createdAt: Long,
    val appVersion: String,
    val libraryCount: Int = 0,
    val extensionCount: Int = 0,
    val covers: List<Cover> = emptyList(),
    val includesDownloads: Boolean = false,
    val storageBytes: Long = 0,
) {
    @Serializable
    data class Cover(val file: String, val source: Long, val url: String)
}
