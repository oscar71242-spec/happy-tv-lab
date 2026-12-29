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

    /**
     * 真的 JPEG 檔、索引寫不進去、而且刪不掉：回報失敗的照片，重新開啟 App 後不可以出現，
     * 仍然要繼續提醒；之後能刪除時要清掉，原有的照片一張都不能少。
     */
    @Test fun failedSaveNeverComesBackAfterRestart() {
        val album = add(add(Album(), 50), 50)
        val old = album.photos.associate { it.id to files.file(it.id).readBytes().toList() }
        val stuck = PhotoFiles(root, limits, delete = { false })
        val block = File(root, "album.txt.tmp/block").apply { mkdirs() }
        assertEquals(SaveResult.FAILED_LEFTOVER to album, stuck.commit(album, staged()))
        block.parentFile!!.deleteRecursively()
        val left = File(root, "photos").listFiles()!!.single { it.extension != "jpg" }
        assertTrue(left.isFile && left.length() == 80L)

        repeat(3) {
            val reopened = PhotoFiles(root, limits, delete = { false })
            assertEquals(album, reopened.load())
            assertTrue("重新開啟後仍要提醒", reopened.hasStray())
            assertEquals("清不掉的檔案也要計入容量", SaveResult.ALBUM_FULL, reopened.commit(album, staged()).first)
        }
        // 索引同時損壞時，也不能把沒有完成的檔案當成照片。
        index.writeText("garbage")
        assertEquals(old.keys, PhotoFiles(root, limits, delete = { false }).load().photos.map { it.id }.toSet())

        val healthy = PhotoFiles(root, limits)
        assertEquals(old.keys, healthy.load().photos.map { it.id }.toSet())
        assertFalse(left.exists())
        assertFalse(healthy.hasStray())
        for ((id, bytes) in old) assertEquals(bytes, healthy.file(id).readBytes().toList())
    }

    /** 在改名前被強制關閉：索引已經有編號，但照片沒有完成。 */
    @Test fun crashBeforeFinalRenameIsNotAPhoto() {
        val album = add(Album())
        val id = "e".repeat(32)
        File(root, "photos/$id.new").writeBytes(ByteArray(80))
        files.save(album.add(id))
        assertEquals(album, PhotoFiles(root, limits).load())
        assertEquals(listOf("${album.main}.jpg"), photoFiles())
    }

    /** 最後改名失敗：目的地被非空資料夾佔住。 */
    @Test fun failedSaveKeepsAlbumAndIndex() {
        val album = add(Album())
        val broken = object : File(File(root, "staged").path) {
            override fun renameTo(dest: File): Boolean = super.renameTo(dest).also {
                File(dest.path.replace(".new", ".jpg"), "x").mkdirs()
            }
        }.apply { writeBytes(ByteArray(80)) }
        assertEquals(SaveResult.FAILED to album, files.commit(album, broken))
        assertEquals(album, PhotoFiles(root, limits).load())
        assertFalse(files.hasStray())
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
