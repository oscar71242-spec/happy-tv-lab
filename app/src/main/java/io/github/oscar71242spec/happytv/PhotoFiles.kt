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
 * - 新照片先以「.new」放入，索引寫好後才改名成「.jpg」；改名成功才算存好。
 *   「.new」一律是還沒完成的檔案，重新開啟 App 後也不會被當成照片。
 * - 任何一步失敗，舊照片都不變。
 * - 刪除時先確認檔案真的消失，才從索引移除；刪不掉就保留並回報。
 * - 索引損壞或缺漏時，保留所有照片檔，不自動刪除。
 */
class PhotoFiles(
    private val root: File,
    private val limits: AlbumLimits = AlbumLimits(),
    private val delete: (File) -> Boolean = File::delete,
) {
    private val dir = File(root, "photos").apply { mkdirs() }
    private val index = File(root, "album.txt")

    /** 沒有完成的檔案；讀不到資料夾時回傳 null。 */
    private fun unfinished(): List<File>? = dir.listFiles()?.filter { it.extension == "new" }

    /** 再試著清除沒有完成的檔案；清不掉或無法確認就回傳 true。只能在沒有存檔進行時呼叫。 */
    fun hasStray(): Boolean {
        unfinished()?.forEach { delete(it) }
        return unfinished()?.isEmpty() != true
    }

    fun file(id: String) = File(dir, "$id.jpg")

    fun load(): Album {
        hasStray()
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
        val used = dir.listFiles().orEmpty().sumOf { it.length() } // 清不掉的檔案也佔容量
        val refusal = when {
            size == 0L -> SaveResult.FAILED
            size > limits.maxPhotoBytes -> SaveResult.TOO_LARGE
            album.photos.size >= Album.MAX || used + size > limits.maxTotalBytes -> SaveResult.ALBUM_FULL
            root.usableSpace < limits.minFreeBytes -> SaveResult.NO_SPACE
            else -> null
        }
        if (refusal != null) return refusal to album
        val id = UUID.randomUUID().toString().replace("-", "")
        val pending = File(dir, "$id.new")
        var indexed = false
        return try {
            check(staged.renameTo(pending) && pending.length() == size) { "無法存檔" }
            val next = album.add(id, place)
            save(next)
            indexed = true
            check(pending.renameTo(file(id))) { "無法完成存檔" }
            SaveResult.SAVED to next
        } catch (_: Exception) {
            // 索引寫不回去也沒關係：沒有對應的 .jpg，讀取時會略過。
            if (indexed) runCatching { save(album) }
            (if (hasStray()) SaveResult.FAILED_LEFTOVER else SaveResult.FAILED) to album
        }
    }

    /** 回傳刪除後的相簿；刪不掉的照片會留在裡面。 */
    fun remove(album: Album, ids: List<String>): Album {
        val gone = ids.filter { delete(file(it)) || !file(it).exists() }
        val next = gone.fold(album) { a, id -> a.remove(id) }
        // 照片已經刪除；索引寫不進去時，下次讀取會略過不存在的檔案。
        runCatching { save(next) }
        return next
    }
}
