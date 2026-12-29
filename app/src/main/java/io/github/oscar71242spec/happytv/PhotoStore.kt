package io.github.oscar71242spec.happytv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/** 照片只存在 App 私有空間；重新編碼後才保存，因此不含拍攝地點等附加資訊。 */
class PhotoStore(context: Context) {
    private val dir = File(context.filesDir, "photos").apply { mkdirs() }
    private val index = File(context.filesDir, "album.txt")
    val tempDir = File(context.cacheDir, "incoming")

    var album by mutableStateOf(load())
        private set

    private fun load(): Album {
        dir.listFiles()?.filter { it.extension != "jpg" }?.forEach { it.delete() }
        val names = dir.listFiles()?.map { it.nameWithoutExtension }?.toSet().orEmpty()
        val loaded = Album.decode(runCatching { index.readText() }.getOrNull(), names)
        // 上次存到一半、沒有登記在相簿裡的檔案不保留。
        (names - loaded.photos.map { it.id }.toSet()).forEach { file(it).delete() }
        return loaded
    }

    private fun file(id: String) = File(dir, "$id.jpg")

    private fun writeSafely(target: File, write: (FileOutputStream) -> Unit) {
        val temp = File(target.parentFile, "${target.name}.tmp")
        try {
            FileOutputStream(temp).use { write(it); it.fd.sync() }
            check(temp.renameTo(target)) { "無法存檔" }
        } finally {
            temp.delete()
        }
    }

    @Synchronized
    fun update(change: (Album) -> Album) {
        val next = change(album)
        if (next == album) return
        writeSafely(index) { it.write(next.encode().toByteArray()) }
        val gone = album.photos.map { it.id } - next.photos.map { it.id }.toSet()
        album = next
        gone.forEach { file(it).delete() }
    }

    private class Rejected(val result: SaveResult) : RuntimeException()

    @Synchronized
    fun import(source: File): SaveResult {
        if (album.photos.size >= Album.MAX) return SaveResult.ALBUM_FULL
        val bitmap = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
                if (info.mimeType !in TYPES) throw Rejected(SaveResult.UNSUPPORTED)
                val size = info.size
                if (size.width.toLong() * size.height > MAX_PIXELS) throw Rejected(SaveResult.TOO_LARGE)
                val (w, h) = fitWithin(size.width, size.height)
                decoder.setTargetSize(w, h)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            }
        } catch (e: Rejected) {
            return e.result
        } catch (_: OutOfMemoryError) {
            return SaveResult.TOO_LARGE
        } catch (_: Exception) {
            return SaveResult.UNSUPPORTED
        }
        val id = UUID.randomUUID().toString().replace("-", "")
        return try {
            writeSafely(file(id)) { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            update { it.add(id) }
            SaveResult.SAVED
        } catch (_: Exception) {
            file(id).delete()
            SaveResult.NO_SPACE
        } finally {
            bitmap.recycle()
        }
    }

    /** 讀不到或損壞時回傳 null，由呼叫端改用下一張。 */
    fun read(id: String, sample: Int = 1): Bitmap? = try {
        BitmapFactory.decodeFile(file(id).path, BitmapFactory.Options().apply { inSampleSize = sample })
    } catch (_: OutOfMemoryError) {
        null
    }

    private companion object {
        const val MAX_PIXELS = 60_000_000L
        val TYPES = setOf("image/jpeg", "image/png", "image/webp", "image/heif", "image/heic")
    }
}
