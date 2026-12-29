package io.github.oscar71242spec.happytv

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** 照片清單與輪播設定。 */
@Composable
fun PhotosScreen(
    store: PhotoStore,
    startAt: String?,
    onImport: () -> Unit,
    onPhoto: (String) -> Unit,
    onBack: () -> Unit,
) {
    val album = store.album
    val first = remember { FocusRequester() }
    val selected = remember { FocusRequester() }
    val target = remember { startAt?.takeIf { id -> album.photos.any { it.id == id } } }
    var notice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        delay(3000) // 剛離開匯入畫面時，最後一張可能還在收尾
        if (withContext(Dispatchers.IO) { store.hasLeftovers() }) notice = "有暫存檔沒有清乾淨，請重新開啟 App 再試。"
    }
    val list = rememberLazyListState(
        initialFirstVisibleItemIndex = album.photos.indexOfFirst { it.id == target }.coerceAtLeast(0),
    )
    InitialFocus(if (target == null) first else selected)

    Box(Modifier.fillMaxSize().background(Night.copy(alpha = .72f)))
    Stage {
        Column(
            Modifier.fillMaxSize().padding(vertical = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.padding(horizontal = 56.dp), Arrangement.spacedBy(12.dp)) {
                Label("照片與輪播", 40.sp, FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    TextButton("匯入照片", onImport, Modifier.focusRequester(first), 18.sp)
                    TextButton("輪播：${intervalText(album.seconds)}", { store.update { it.nextInterval() } }, size = 18.sp)
                    TextButton("淡入淡出：${if (album.fade) "開" else "關"}", { store.update { it.copy(fade = !it.fade) } }, size = 18.sp)
                    if (album.photos.isNotEmpty()) {
                        ConfirmButton("全部刪除", "再按一次全部刪除", 18.sp) {
                            first.requestFocus()
                            notice = if (store.remove(store.album.photos.map { it.id })) null
                            else "有照片沒有刪除成功，請再試一次。"
                        }
                    }
                }
                Label(
                    notice ?: if (album.photos.isEmpty()) "還沒有照片。照片只會存在這台電視裡。"
                    else "共 ${album.photos.size} 張，最多 ${Album.MAX} 張。選一張可以設為預設、調整位置或刪除。",
                    17.sp, color = Muted,
                )
            }
            LazyRow(
                state = list,
                contentPadding = PaddingValues(horizontal = 56.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(album.photos, key = { it.id }) { photo ->
                    val number = album.photos.indexOf(photo) + 1
                    TvButton(
                        { onPhoto(photo.id) },
                        if (photo.id == target) Modifier.focusRequester(selected) else Modifier,
                    ) {
                        Column(Modifier.padding(8.dp), Arrangement.spacedBy(6.dp)) {
                            Thumbnail(store, photo.id)
                            Label(if (photo.id == album.main) "照片 $number・預設" else "照片 $number", 16.sp)
                        }
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            Box(Modifier.padding(horizontal = 56.dp)) { TextButton("返回設定", onBack, size = 18.sp) }
        }
    }
}

@Composable
private fun Thumbnail(store: PhotoStore, id: String) {
    val image by produceState<Bitmap?>(null, id) {
        value = withContext(Dispatchers.IO) { store.read(id, sample = 4) }
    }
    Box(Modifier.size(192.dp, 108.dp).background(Night), Alignment.Center) {
        image?.let {
            androidx.compose.foundation.Image(
                it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
            )
        }
    }
}

/** 單張照片：直接以首頁的樣子預覽，方便確認有沒有遮到臉。 */
@Composable
fun PhotoScreen(store: PhotoStore, id: String, onBack: () -> Unit) {
    val photo = store.album.photos.firstOrNull { it.id == id } ?: return
    val first = remember { FocusRequester() }
    val loaded by produceState<Pair<Boolean, Bitmap?>>(false to null, id) {
        value = true to withContext(Dispatchers.IO) { store.read(id) }
    }
    val previewButton = remember { FocusRequester() }
    var preview by remember { mutableStateOf<Boolean?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }

    Box(Modifier.fillMaxSize().background(Night))
    loaded.second?.let { PhotoLayer(it, photo.place) }
    Shade()
    if (preview == true) {
        // 和真正的首頁使用同一個畫面；按 OK 或返回就結束預覽。
        BackHandler { preview = false }
        HomeScreen(HomeCard.PETS, onFocused = {}, onOpen = { preview = false })
        return
    }
    InitialFocus(if (preview == null) first else previewButton)
    Stage {
        Clock(Modifier.offset(56.dp, 76.dp))
        if (loaded.first && loaded.second == null) {
            Label("這張照片讀不到，可以刪除後重新匯入。", 20.sp, modifier = Modifier.offset(56.dp, 250.dp))
        }
        Column(Modifier.offset(56.dp, 392.dp), Arrangement.spacedBy(16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                TextButton("位置：${photo.place.title}", { store.update { it.move(id) } }, Modifier.focusRequester(first), 18.sp)
                TextButton(
                    if (store.album.main == id) "已是預設照片" else "設為預設照片",
                    { store.update { it.copy(main = id) } }, size = 18.sp,
                )
                TextButton("首頁預覽", { preview = true }, Modifier.focusRequester(previewButton), 18.sp)
                ConfirmButton("刪除", "再按一次刪除", 18.sp) {
                    if (store.remove(listOf(id))) onBack() else notice = "沒有刪除成功，照片還在，請再試一次。"
                }
                TextButton("返回", onBack, size = 18.sp)
            }
            Label(notice ?: if (photo.place == Place.CENTER && loaded.second?.let { it.height > it.width } == true) {
                "直式照片置中會裁掉較多，臉可能被卡片擋住；建議改成偏左或偏右。"
            } else "「位置」可切換置中、偏左、偏右；「首頁預覽」可確認有沒有遮到臉。", 15.sp, color = Muted)
        }
    }
}

/** 要按兩次才會執行；移開焦點就取消。 */
@Composable
private fun ConfirmButton(text: String, confirm: String, size: androidx.compose.ui.unit.TextUnit, action: () -> Unit) {
    var armed by remember { mutableStateOf(false) }
    TextButton(
        if (armed) confirm else text,
        { if (armed) { armed = false; action() } else armed = true },
        Modifier.onFocusChanged { if (!it.hasFocus) armed = false },
        size,
    )
}

/** 匯入畫面。進入才開始接收；離開、切到背景、待機、逾時或傳完都會關閉。 */
@Composable
fun ImportScreen(store: PhotoStore, onBack: () -> Unit) {
    var round by remember { mutableIntStateOf(0) }
    Box(Modifier.fillMaxSize().background(Night.copy(alpha = .86f)))
    key(round) { ImportSession(store, onAgain = { round++ }, onBack = onBack) }
}

private sealed interface ImportState {
    data object Starting : ImportState
    data class Open(val link: String) : ImportState
    data class Ended(val title: String, val detail: String) : ImportState
}

@Composable
private fun ImportSession(store: PhotoStore, onAgain: () -> Unit, onBack: () -> Unit) {
    val owner = LocalLifecycleOwner.current
    val focus = remember { FocusRequester() }
    var state by remember { mutableStateOf<ImportState>(ImportState.Starting) }
    var count by remember { mutableIntStateOf(0) }
    val limits = remember { ServerLimits() }
    InitialFocus(focus)

    DisposableEffect(Unit) {
        val network = findLanAddress()
        val server = network?.let { (address, prefix) ->
            PhotoServer(
                address, prefix, store.tempRoot, store::prepare, store::commit,
                onSaved = { count = it },
                onClosed = { reason, total -> state = ended(reason, total) },
                limits = limits,
                networkOk = { stillOnLan(address) },
            )
        }
        if (server == null) {
            state = ImportState.Ended("找不到家中網路", "請確認電視已連上 Wi-Fi 或網路線，再試一次。")
        } else {
            try {
                server.start()
                state = ImportState.Open(server.link)
            } catch (_: Exception) {
                server.close()
                state = ImportState.Ended("無法開始接收", "請再試一次。")
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) server?.close()
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            server?.close()
        }
    }

    Stage {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 56.dp, vertical = 40.dp),
            horizontalArrangement = Arrangement.spacedBy(48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val now = state
            Column(Modifier.weight(1f), Arrangement.spacedBy(14.dp)) {
                Label((now as? ImportState.Ended)?.title ?: "用手機傳照片", 40.sp, FontWeight.SemiBold)
                when (now) {
                    ImportState.Starting -> Label("準備中", 20.sp, color = Muted)
                    is ImportState.Open -> {
                        Label("1. 手機連上和電視相同的 Wi-Fi", 20.sp)
                        Label("2. 用手機相機掃描右邊的 QR Code", 20.sp)
                        Label("3. 選擇照片，等手機顯示完成", 20.sp)
                        Label("已收到 $count 張", 24.sp, FontWeight.SemiBold, Amber)
                        Remaining(limits.sessionMillis)
                        Label("傳輸沒有加密，同一個 Wi-Fi 的人理論上可能攔截到照片。請只在自己家裡的 Wi-Fi 使用，不要用公共或訪客網路。離開這個畫面就會停止接收。", 16.sp, color = Muted)
                    }
                    is ImportState.Ended -> Label(now.detail, 20.sp, color = Muted)
                }
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(14.dp)) {
                    TextButton(if (now is ImportState.Ended) "返回照片" else "停止並返回", onBack, Modifier.focusRequester(focus), 18.sp)
                    if (now is ImportState.Ended) TextButton("再匯入一次", onAgain, size = 18.sp)
                }
            }
            if (now is ImportState.Open) QrCode(now.link)
        }
    }
}

private fun ended(reason: CloseReason, total: Int): ImportState.Ended {
    val received = if (total > 0) "已存好 $total 張照片。" else "沒有收到照片。"
    return when (reason) {
        CloseReason.DONE -> ImportState.Ended("匯入完成", "$received 已停止接收。")
        CloseReason.TIMEOUT -> ImportState.Ended("時間到，已停止接收", received)
        CloseReason.TOO_MANY_ERRORS -> ImportState.Ended("已停止接收", "收到太多次無效的連線。$received")
        CloseReason.NETWORK -> ImportState.Ended("網路已改變，已停止接收", received)
        CloseReason.LEFT, CloseReason.FAILED -> ImportState.Ended("已停止接收", received)
    }
}

@Composable
private fun Remaining(total: Long) {
    var minutes by remember { mutableIntStateOf((total / 60_000).toInt()) }
    LaunchedEffect(Unit) {
        while (minutes > 1) {
            delay(60_000)
            minutes--
        }
    }
    Label("約 $minutes 分鐘後自動停止接收", 18.sp, color = Muted)
}

@Composable
private fun QrCode(link: String) {
    val code = remember(link) {
        QRCodeWriter().encode(
            link, BarcodeFormat.QR_CODE, 0, 0,
            mapOf(EncodeHintType.MARGIN to 4, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M),
        )
    }
    Canvas(Modifier.size(300.dp)) {
        drawRect(Color.White)
        val cell = kotlin.math.floor(size.width / code.width)
        val start = kotlin.math.floor((size.width - cell * code.width) / 2)
        for (y in 0 until code.height) for (x in 0 until code.width) {
            if (code[x, y]) drawRect(Color.Black, Offset(start + x * cell, start + y * cell), Size(cell, cell))
        }
    }
}

/** 只檢查有沒有內建檔案選擇器，不會開啟它。電視系統常以空殼程式代替，視為沒有。 */
fun filePickerText(context: Context): String {
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
    val found = context.packageManager.resolveActivity(intent, 0)?.activityInfo?.packageName
    return if (found == null || "stub" in found) "沒有" else "有（$found）"
}
