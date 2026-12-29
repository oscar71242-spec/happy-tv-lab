package io.github.oscar71242spec.happytv

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoFilesTest {
    private val root: File = Files.createTempDirectory("album").toFile()
    private val limits = AlbumLimits(maxPhotoBytes = 100, maxTotalBytes = 250, minFreeBytes = 0)
    private val files = PhotoFiles(root, limits)
    private val index = File(root, "album.txt")

    @After fun cleanUp() { root.deleteRecursively() }

    private fun staged(size: Int = 80) = File(root, "staged").apply { writeBytes(ByteArray(size) { 1 }) }
    private fun photoFiles() = File(root, "photos").list()!!.toList()

    private fun add(album: Album, size: Int = 80): Album {
        val (result, next) = files.commit(album, staged(size))
        assertEquals(SaveResult.SAVED, result)
        return next
    }

    @Test fun savedPhotosSurviveReload() {
        val album = add(add(Album()))
        assertEquals(album, files.load())
        assertEquals(2, photoFiles().size)
    }

    @Test fun totalAndSingleSizeAreLimited() {
        val album = add(add(add(Album())))
        assertEquals(SaveResult.ALBUM_FULL to album, files.commit(album, staged()))
        assertEquals(SaveResult.TOO_LARGE, files.commit(Album(), staged(101)).first)
        assertEquals(SaveResult.FAILED, files.commit(Album(), staged(0)).first)
        assertEquals(3, photoFiles().size)
        assertEquals(album, files.load())
    }

    @Test fun lowSpaceKeepsOldPhotos() {
        val album = add(Album())
        val full = PhotoFiles(root, limits.copy(minFreeBytes = Long.MAX_VALUE))
        assertEquals(SaveResult.NO_SPACE to album, full.commit(album, staged()))
        assertEquals(album, files.load())
    }

    @Test fun failedIndexWriteRollsBackTheNewPhoto() {
        val album = add(Album())
        File(root, "album.txt.tmp").mkdirs()
        File(root, "album.txt.tmp/block").writeText("x")
        assertEquals(SaveResult.FAILED to album, files.commit(album, staged()))
        assertEquals(1, photoFiles().size)
        assertEquals(album, files.load())
    }

    /** 用連結把 photos 指向唯讀位置不可靠，所以改用「目標變成刪不掉的資料夾」模擬清除失敗。 */
    @Test fun failedRollbackIsReportedAndRetried() {
        val album = add(Album())
        val photos = File(root, "photos")
        File(root, "album.txt.tmp/block").mkdirs()
        // 索引寫入失敗後、清除之前，新檔案被換成非空資料夾。
        val stuck = object : File(File(root, "staged").path) {
            override fun renameTo(dest: File): Boolean = File(dest, "x").mkdirs()
        }.apply { writeBytes(ByteArray(80)) }
        assertEquals(SaveResult.FAILED_LEFTOVER to album, files.commit(album, stuck))
        assertTrue(files.hasStray())
        photos.listFiles()!!.first { it.isDirectory }.let { File(it, "x").delete() }
        assertFalse("可以清除後就不再回報", files.hasStray())
        assertEquals(1, photoFiles().size)
    }

    @Test fun missingStagedFileChangesNothing() {
        val album = add(Album())
        assertEquals(SaveResult.FAILED to album, files.commit(album, File(root, "none")))
        assertEquals(album, files.load())
    }

    @Test fun deleteReallyRemovesTheFile() {
        val album = add(add(Album()))
        val next = files.remove(album, listOf(album.main!!))
        assertEquals(1, next.photos.size)
        assertEquals(listOf("${next.main}.jpg"), photoFiles())
        assertEquals(next, files.load())
    }

    @Test fun failedDeleteIsReportedAndPhotoStaysListed() {
        val album = add(add(Album()))
        val stuck = album.photos[0].id
        // 換成刪不掉的非空資料夾，模擬刪除失敗。
        files.file(stuck).delete()
        File(files.file(stuck), "x").mkdirs()
        val next = files.remove(album, album.photos.map { it.id })
        assertEquals(listOf(stuck), next.photos.map { it.id })
    }

    @Test fun damagedOrPartialIndexKeepsEveryFile() {
        val album = add(add(add(Album())))
        val good = index.readText()
        for (text in listOf("", "garbage", good.take(good.length / 2), good.replace("photo ${album.photos[1].id} CENTER\n", ""))) {
            index.writeText(text)
            assertEquals(album.photos.map { it.id }.toSet(), files.load().photos.map { it.id }.toSet())
            assertEquals(3, photoFiles().size)
        }
        index.delete()
        assertEquals(3, files.load().photos.size)
    }

    @Test fun crashBetweenFileAndIndexKeepsThePhoto() {
        val album = add(Album())
        val extra = "f".repeat(32)
        files.file(extra).writeBytes(ByteArray(10))
        val loaded = files.load()
        assertEquals(listOf(album.main, extra), loaded.photos.map { it.id })
        assertTrue(files.file(extra).exists())
        assertFalse(loaded.main == extra)
    }
}
