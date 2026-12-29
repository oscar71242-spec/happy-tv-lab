package io.github.oscar71242spec.happytv

import android.graphics.Bitmap
import android.util.Log
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private class Slide(val photo: Photo, val bitmap: Bitmap)

private suspend fun PhotoStore.firstReadable(photos: List<Photo>): Slide? = withContext(Dispatchers.IO) {
    photos.firstNotNullOfOrNull { photo -> read(photo.id)?.let { Slide(photo, it) } }
}

/**
 * 首頁背景：有照片就顯示預設照片並依設定輪播，否則顯示原創風景。
 * 記憶體中最多同時有兩張照片（目前這張與淡入中的下一張）。
 */
@Composable
fun Backdrop(store: PhotoStore, playing: Boolean) {
    val album = store.album
    val owner = LocalLifecycleOwner.current
    var current by remember { mutableStateOf<Slide?>(null) }
    var next by remember { mutableStateOf<Slide?>(null) }
    val alpha = remember { Animatable(0f) }

    // 相簿有變動時，重新從預設照片開始。
    LaunchedEffect(album) {
        next = null
        alpha.snapTo(0f)
        current = store.firstReadable(album.fromMain())
    }
    LaunchedEffect(album, playing) {
        if (!playing || album.seconds == 0 || album.photos.size < 2) return@LaunchedEffect
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // 上次淡入到一半被中斷時，先收尾。
            next?.let { current = it }
            next = null
            alpha.snapTo(0f)
            while (true) {
                delay(album.seconds * 1000L)
                val slide = store.firstReadable(album.after(current?.photo?.id)) ?: continue
                // 只有測試建置會記錄，用來確認離開首頁後真的停止。
                if (BuildConfig.DEBUG) Log.d("HappyTvSlide", "next")
                if (album.fade) {
                    next = slide
                    alpha.animateTo(1f, tween(800))
                }
                current = slide
                next = null
                alpha.snapTo(0f)
            }
        }
    }

    Landscape(visible = current == null)
    current?.let { PhotoLayer(it.bitmap, it.photo.place) { 1f } }
    next?.let { PhotoLayer(it.bitmap, it.photo.place) { alpha.value } }
    Shade()
}

@Composable
fun PhotoLayer(bitmap: Bitmap, place: Place, alpha: () -> Float = { 1f }) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    Canvas(Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha() }) {
        val f = placePhoto(image.width, image.height, size.width, size.height, place)
        drawRect(Night)
        drawImage(
            image,
            dstOffset = IntOffset(f.left.roundToInt(), f.top.roundToInt()),
            dstSize = IntSize(f.width.roundToInt(), f.height.roundToInt()),
            filterQuality = FilterQuality.Medium,
        )
        // 照片沒有填滿畫面時，讓內側邊緣自然融入底色。
        val soft = f.width * .18f
        if (f.left > 1f) {
            drawRect(
                Brush.horizontalGradient(listOf(Night, Color.Transparent), f.left, f.left + soft),
                Offset(f.left - 1f, 0f), Size(soft + 1f, size.height),
            )
        }
        val right = f.left + f.width
        if (right < size.width - 1f) {
            drawRect(
                Brush.horizontalGradient(listOf(Color.Transparent, Night), right - soft, right),
                Offset(right - soft, 0f), Size(soft + 1f, size.height),
            )
        }
    }
}

/** 左側與下方加深，確保文字在任何照片上都看得清楚。 */
@Composable
fun Shade() {
    Canvas(Modifier.fillMaxSize()) {
        drawRect(
            Brush.horizontalGradient(
                0f to Night.copy(alpha = .78f), .58f to Color.Transparent, endX = size.width,
            ),
        )
        drawRect(
            Brush.verticalGradient(
                .45f to Color.Transparent, .95f to Night.copy(alpha = .90f), endY = size.height,
            ),
        )
    }
}
