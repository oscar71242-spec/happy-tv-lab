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

/** 照片只存在 App 私有空間；重新編碼後才保存，因此不含拍攝地點等附加資訊。 */
class PhotoStore private constructor(context: Context) {
    private val files = PhotoFiles(context.filesDir)

    /** 每次匯入在這裡面使用各自的資料夾。 */
    val tempRoot = File(context.cacheDir, "incoming")

    init {
        // 上次被強制關閉或當機時，可能留下還沒處理的原始照片。
        tempRoot.deleteRecursively()
    }

    var album by mutableStateOf(files.load())
        private set

    /** 讀不到資料夾內容時，也當成沒有清乾淨。 */
    @Synchronized
    fun hasLeftovers(): Boolean = files.hasStray() || (tempRoot.exists() && tempRoot.list()?.isEmpty() != true)

    @Synchronized
    fun update(change: (Album) -> Album): Boolean {
        val next = change(album)
        return runCatching { files.save(next); album = next }.isSuccess
    }

    /** 全部確實刪除才回傳 true。 */
    @Synchronized
    fun remove(ids: List<String>): Boolean {
        album = files.remove(album, ids)
        return album.photos.none { it.id in ids }
    }

    private class Rejected(val result: SaveResult) : RuntimeException()

    /** 解碼並重新編碼到暫存檔；這一步不會改動相簿。 */
    fun prepare(source: File, staged: File): SaveResult {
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
        return try {
            FileOutputStream(staged).use {
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it))
                it.fd.sync()
            }
            SaveResult.SAVED
        } catch (_: Exception) {
            SaveResult.FAILED
        } finally {
            bitmap.recycle()
        }
    }

    /** 很快完成的最後一步；由 PhotoServer 在「尚未關閉」的保護下呼叫。 */
    @Synchronized
    fun commit(staged: File): SaveResult {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(staged.path, size)
        val (result, next) = files.commit(album, staged, defaultPlace(size.outWidth, size.outHeight))
        album = next
        return result
    }

    /** 讀不到或損壞時回傳 null，由呼叫端改用下一張。 */
    fun read(id: String, sample: Int = 1): Bitmap? = try {
        BitmapFactory.decodeFile(files.file(id).path, BitmapFactory.Options().apply { inSampleSize = sample })
    } catch (_: OutOfMemoryError) {
        null
    }

    companion object {
        private const val MAX_PIXELS = 60_000_000L
        private val TYPES = setOf("image/jpeg", "image/png", "image/webp", "image/heif", "image/heic")

        @Volatile private var shared: PhotoStore? = null

        /** 整個 App 只有一份，避免畫面重建時出現兩份不同步的相簿。 */
        fun get(context: Context): PhotoStore = shared ?: synchronized(this) {
            shared ?: PhotoStore(context.applicationContext).also { shared = it }
        }
    }
}
