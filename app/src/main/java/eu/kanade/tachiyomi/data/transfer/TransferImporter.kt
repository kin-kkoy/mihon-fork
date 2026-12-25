package eu.kanade.tachiyomi.data.transfer

import android.content.Context
import android.net.Uri
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.Inject
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import eu.kanade.tachiyomi.util.storage.DiskUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.storage.service.StorageManager
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream

/** Restores the "Move to new phone" file, see [TransferArchive]. Importing the same file again is safe. */
@Inject
class TransferImporter(
    private val context: Context,
    private val backupRestorerFactory: BackupRestorer.Factory,
    private val backupNotifier: BackupNotifier,
    private val mangaRepository: MangaRepository,
    private val updateManga: UpdateManga,
    private val coverCache: CoverCache,
    private val downloadCache: DownloadCache,
    private val storageManager: StorageManager,
) {

    fun readManifest(uri: Uri): TransferManifest = open(uri).use(TransferArchive::readManifest)

    /** Returns what couldn't be imported. One bad extension, cover or page doesn't stop the rest. */
    suspend fun import(uri: Uri, onProgress: (String, Long, Long) -> Unit): List<String> {
        val problems = mutableListOf<String>()
        val temp = File.createTempFile("transfer", ".tmp", context.cacheDir)
        var complete = false

        try {
            open(uri).use { zip ->
                val manifest = TransferArchive.readManifest(zip)
                val storage = if (manifest.includesDownloads) Storage(manifest) else null
                val covers = manifest.covers.associateBy { it.file }
                var copied = 0L

                while (true) {
                    currentCoroutineContext().ensureActive()
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    when {
                        name == TransferArchive.END -> complete = true
                        name == TransferArchive.BACKUP -> {
                            zip.copyTo(temp)
                            val errors = backupRestorerFactory.create(backupNotifier, false)
                                .restore(Uri.fromFile(temp), RestoreOptions())
                            if (errors > 0) problems += "Library: $errors errors, listed in the restore notification"
                        }
                        name.startsWith(TransferArchive.EXTENSIONS) -> {
                            onProgress("Installing extensions", 0, 0)
                            zip.copyTo(temp)
                            problems.collect(name) { installExtension(temp) }
                        }
                        name.startsWith(TransferArchive.COVERS) -> {
                            zip.copyTo(temp)
                            val cover = covers[name.removePrefix(TransferArchive.COVERS)] ?: continue
                            problems.collect(name) { restoreCover(cover, temp) }
                        }
                        storage != null &&
                            (name.startsWith(TransferArchive.DOWNLOADS) || name.startsWith(TransferArchive.LOCAL)) -> {
                            onProgress("Copying downloads", copied, manifest.storageBytes)
                            // A page that can't be read from the file ends the import, as nothing after it can either
                            copied += storage.write(name, zip)
                        }
                    }
                }
            }
        } finally {
            temp.delete()
            downloadCache.invalidateCache()
        }

        if (!complete) {
            throw IOException("The file is cut short. Copy it from the old phone again, then import it again")
        }
        return problems
    }

    private fun open(uri: Uri): ZipInputStream {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Couldn't open the file")
        return ZipInputStream(BufferedInputStream(input, BUFFER_SIZE))
    }

    private fun ZipInputStream.copyTo(file: File) = file.outputStream().use { copyTo(it, BUFFER_SIZE) }

    private suspend fun MutableList<String>.collect(name: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to import $name" }
            add("$name: ${e.message}")
        }
    }

    /**
     * Installs the extension into the app itself, which needs no confirmation. It still only loads if it's signed by
     * one of the restored extension stores; any other one has to be trusted by hand, as always.
     */
    private fun installExtension(apk: File) {
        val extension = ExtensionLoader.getArchivePackageInfo(context, apk) ?: throw IOException("Unreadable extension")
        val installed = ExtensionLoader.getExtensionPackageInfoFromPkgName(context, extension.packageName)
        @Suppress("DEPRECATION")
        if (installed != null && installed.versionCode >= extension.versionCode) return
        ExtensionLoader.installPrivateExtensionFile(context, apk, extension)
    }

    private suspend fun restoreCover(cover: TransferManifest.Cover, file: File) {
        val manga = mangaRepository.getMangaByUrlAndSourceId(cover.url, cover.source)
            ?: throw IOException("Its entry wasn't restored")
        file.inputStream().use { coverCache.setCustomCoverToCache(manga, it) }
        updateManga.awaitUpdateCoverLastModified(manga.id)
    }

    /** Writes into the storage folder, remembering the folders it's been to since looking one up is slow. */
    private inner class Storage(manifest: TransferManifest) {
        private val downloads = storageManager.getDownloadsDirectory()
            ?: throw IOException("Choose a storage location first")
        private val local = storageManager.getLocalSourceDirectory()
            ?: throw IOException("Choose a storage location first")

        private val directories = mutableMapOf<String, UniFile>()

        init {
            val available = DiskUtil.getAvailableStorageSpace(downloads)
            if (available != -1L && available < manifest.storageBytes) {
                throw IOException("There isn't enough free space for the downloads")
            }
        }

        fun write(name: String, zip: ZipInputStream): Long {
            val isDownload = name.startsWith(TransferArchive.DOWNLOADS)
            val root = if (isDownload) downloads else local
            val prefix = if (isDownload) TransferArchive.DOWNLOADS else TransferArchive.LOCAL
            val path = TransferArchive.splitPath(name.removePrefix(prefix))
            val fileName = path.last()

            var directory = root
            var directoryPath = prefix
            path.dropLast(1).forEach { part ->
                directoryPath += "$part/"
                directory = directories.getOrPut(directoryPath) {
                    directory.createDirectory(part) ?: throw IOException("Couldn't create the folder $part")
                }
            }

            directory.findFile(fileName)?.delete()
            val file = directory.createFile(fileName) ?: throw IOException("Couldn't create $fileName")
            val size = try {
                file.openOutputStream().use { zip.copyTo(it, BUFFER_SIZE) }
            } catch (e: Exception) {
                file.delete()
                throw e
            }
            // Some storage providers add an extension of their own
            if (file.name != fileName) file.renameTo(fileName)
            return size
        }
    }
}

private const val BUFFER_SIZE = 256 * 1024
