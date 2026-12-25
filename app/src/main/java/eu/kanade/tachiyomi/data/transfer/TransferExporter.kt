package eu.kanade.tachiyomi.data.transfer

import android.content.Context
import android.net.Uri
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.storage.service.StorageManager
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Writes the "Move to new phone" file, see [TransferArchive]. */
@Inject
class TransferExporter(
    private val context: Context,
    private val backupCreatorFactory: BackupCreator.Factory,
    private val extensionManager: ExtensionManager,
    private val getFavorites: GetFavorites,
    private val coverCache: CoverCache,
    private val storageManager: StorageManager,
) {

    private class StorageFile(val path: String, val file: UniFile, val size: Long)

    suspend fun export(uri: Uri, includeDownloads: Boolean, onProgress: (String, Long, Long) -> Unit) {
        val target = UniFile.fromUri(context, uri) ?: throw IOException("Couldn't create the file")
        val backup = File.createTempFile("transfer", ".tachibk", context.cacheDir)
        try {
            onProgress("Backing up the library", 0, 0)
            backupCreatorFactory.create(isAutoBackup = false)
                .backup(Uri.fromFile(backup), BackupOptions(privateSettings = true))

            val extensions = extensionFiles()
            val favorites = getFavorites.await()
            val covers = favorites.filter { coverCache.getCustomCoverFile(it.id).exists() }

            onProgress("Looking through the downloads", 0, 0)
            val storageFiles = if (includeDownloads) {
                buildList {
                    storageManager.getDownloadsDirectory()?.let { collect(it, TransferArchive.DOWNLOADS, this) }
                    storageManager.getLocalSourceDirectory()?.let { collect(it, TransferArchive.LOCAL, this) }
                }
            } else {
                emptyList()
            }
            val storageBytes = storageFiles.sumOf { it.size }

            val manifest = TransferManifest(
                createdAt = System.currentTimeMillis(),
                appVersion = BuildConfig.VERSION_NAME,
                libraryCount = favorites.size,
                extensionCount = extensions.size,
                covers = covers.mapIndexed { index, manga ->
                    TransferManifest.Cover(file = "$index", source = manga.source, url = manga.url)
                },
                includesDownloads = includeDownloads,
                storageBytes = storageBytes,
            )

            val output = target.openOutputStream()
            // Force overwrite when an existing file was picked
            (output as? FileOutputStream)?.channel?.truncate(0)
            ZipOutputStream(BufferedOutputStream(output, BUFFER_SIZE)).use { zip ->
                // Everything in here is compressed already
                zip.setLevel(Deflater.NO_COMPRESSION)

                zip.add(TransferArchive.MANIFEST, TransferArchive.encode(manifest).inputStream())
                zip.add(TransferArchive.BACKUP, backup.inputStream())
                extensions.forEach { (pkgName, file) ->
                    zip.add("${TransferArchive.EXTENSIONS}$pkgName.apk", file.inputStream())
                }
                covers.forEachIndexed { index, manga ->
                    zip.add("${TransferArchive.COVERS}$index", coverCache.getCustomCoverFile(manga.id).inputStream())
                }

                var written = 0L
                storageFiles.forEach {
                    currentCoroutineContext().ensureActive()
                    onProgress("Copying downloads", written, storageBytes)
                    zip.add(it.path, it.file.openInputStream())
                    written += it.size
                }

                zip.add(TransferArchive.END, ByteArray(0).inputStream())
            }
        } catch (e: Throwable) {
            // Half a file would only look like a usable one
            target.delete()
            throw e
        } finally {
            backup.delete()
        }
    }

    private suspend fun extensionFiles(): Map<String, File> {
        val installed = extensionManager.getLoadedExtensions() + extensionManager.getNotLoadedExtensions()
        return installed
            .map { it.pkgName }
            .distinct()
            .mapNotNull { pkgName ->
                ExtensionLoader.getExtensionPackageInfoFromPkgName(context, pkgName)
                    ?.applicationInfo
                    ?.sourceDir
                    ?.let { pkgName to File(it) }
            }
            .toMap()
    }

    private suspend fun collect(directory: UniFile, path: String, into: MutableList<StorageFile>) {
        currentCoroutineContext().ensureActive()
        directory.listFiles().orEmpty().forEach { file ->
            val name = file.name ?: return@forEach
            when {
                // Unfinished downloads and .nomedia, which the new phone makes itself
                name.endsWith(TMP_SUFFIX) || name.startsWith(".") -> Unit
                file.isDirectory -> collect(file, "$path$name/", into)
                else -> into += StorageFile("$path$name", file, file.length())
            }
        }
    }

    private fun ZipOutputStream.add(name: String, input: InputStream) {
        input.use {
            putNextEntry(ZipEntry(name))
            it.copyTo(this, BUFFER_SIZE)
            closeEntry()
        }
    }
}

private const val TMP_SUFFIX = "_tmp"
private const val BUFFER_SIZE = 256 * 1024
