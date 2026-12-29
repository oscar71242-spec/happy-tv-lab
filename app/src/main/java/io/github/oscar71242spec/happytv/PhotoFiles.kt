package io.github.oscar71242spec.happytv

import java.io.File
import java.io.FileOutputStream
import java.util.UUID

data class AlbumLimits(
    val maxPhotoBytes: Long = 6L * 1024 * 1024,
    val maxTotalBytes: Long = 80L * 1024 * 1024,
    val minFreeBytes: Long = 100L * 1024 * 1024,
)

/**
 * 相簿檔案。原則：
 * - 新照片完整寫好後才改名放入，再更新索引；任何一步失敗，舊照片與舊索引都不變。
 * - 刪除時先確認檔案真的消失，才從索引移除；刪不掉就保留並回報。
 * - 索引損壞或缺漏時，保留所有照片檔，不自動刪除。
 */
class PhotoFiles(private val root: File, private val limits: AlbumLimits = AlbumLimits()) {
    private val dir = File(root, "photos").apply { mkdirs() }
    private val index = File(root, "album.txt")

    /** 存檔失敗又刪不掉的檔案；每次操作都會再試著清除。 */
    private val stray = mutableSetOf<String>()

    fun hasStray(): Boolean {
        stray.removeAll { file(it).delete() || !file(it).exists() }
        return stray.isNotEmpty()
    }

    fun file(id: String) = File(dir, "$id.jpg")

    fun load(): Album {
        val ids = dir.listFiles().orEmpty().filter { it.isFile && it.extension == "jpg" }
            .sortedBy { it.lastModified() }.map { it.nameWithoutExtension }
        return Album.decode(runCatching { index.readText() }.getOrNull(), ids)
    }

    fun save(album: Album) {
        val temp = File(root, "album.txt.tmp")
        try {
            FileOutputStream(temp).use { it.write(album.encode().toByteArray()); it.fd.sync() }
            check(temp.renameTo(index)) { "無法更新索引" }
        } finally {
            temp.delete()
        }
    }

    fun commit(album: Album, staged: File, place: Place = Place.CENTER): Pair<SaveResult, Album> {
        val size = staged.length()
        val used = album.photos.sumOf { file(it.id).length() }
        val refusal = when {
            size == 0L -> SaveResult.FAILED
            album.photos.size >= Album.MAX || used + size > limits.maxTotalBytes -> SaveResult.ALBUM_FULL
            size > limits.maxPhotoBytes -> SaveResult.TOO_LARGE
            root.usableSpace < limits.minFreeBytes -> SaveResult.NO_SPACE
            else -> null
        }
        if (refusal != null) return refusal to album
        val id = UUID.randomUUID().toString().replace("-", "")
        val target = file(id)
        return try {
            check(staged.renameTo(target) && target.length() == size) { "無法存檔" }
            val next = album.add(id, place)
            save(next)
            SaveResult.SAVED to next
        } catch (_: Exception) {
            stray += id
            (if (hasStray()) SaveResult.FAILED_LEFTOVER else SaveResult.FAILED) to album
        }
    }

    /** 回傳刪除後的相簿；刪不掉的照片會留在裡面。 */
    fun remove(album: Album, ids: List<String>): Album {
        val gone = ids.filter { file(it).delete() || !file(it).exists() }
        val next = gone.fold(album) { a, id -> a.remove(id) }
        // 照片已經刪除；索引寫不進去時，下次讀取會略過不存在的檔案。
        runCatching { save(next) }
        return next
    }
}
