package eu.kanade.tachiyomi.data.transfer

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class TransferArchiveTest {

    private val manifest = TransferManifest(
        createdAt = 1L,
        appVersion = "2.2.0",
        libraryCount = 2,
        covers = listOf(TransferManifest.Cover(file = "0", source = 5L, url = "/manga/ü")),
        includesDownloads = true,
        storageBytes = 3L,
    )

    @Test
    fun `manifest and the entries after it are read back`() {
        val page = byteArrayOf(1, 2, 3)
        val path = "${TransferArchive.DOWNLOADS}Source (EN)/Títle 日本/Ch. 1/001.jpg"

        val zip = zip(TransferArchive.MANIFEST to TransferArchive.encode(manifest), path to page)

        TransferArchive.readManifest(zip) shouldBe manifest
        zip.nextEntry?.name shouldBe path
        zip.readBytes() shouldBe page
        zip.nextEntry shouldBe null
    }

    @Test
    fun `other zips and newer versions are refused`() {
        assertThrows<IOException> { TransferArchive.readManifest(zip("photo.jpg" to byteArrayOf(1))) }
        assertThrows<IOException> {
            val newer = TransferArchive.encode(manifest.copy(version = TransferArchive.VERSION + 1))
            TransferArchive.readManifest(zip(TransferArchive.MANIFEST to newer))
        }
    }

    @Test
    fun `paths can't leave the folder`() {
        TransferArchive.splitPath("Source/Title/Ch. 1.cbz") shouldBe listOf("Source", "Title", "Ch. 1.cbz")
        listOf("../x", "a/../../x", "/x", "a//x", "").forEach {
            assertThrows<IOException> { TransferArchive.splitPath(it) }
        }
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ZipInputStream {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            zip.setLevel(Deflater.NO_COMPRESSION)
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content)
                zip.closeEntry()
            }
        }
        return ZipInputStream(bytes.toByteArray().inputStream())
    }
}
