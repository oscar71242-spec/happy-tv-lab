package io.github.oscar71242spec.happytv

import android.os.Build
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Text
import java.time.LocalDateTime
import kotlinx.coroutines.delay

internal val Night = Color(0xFF0A111C)
internal val Panel = Color(0xFF252A32)
internal val PanelFocused = Color(0xFF42362B)
internal val Amber = Color(0xFFFFC66D)
internal val Cream = Color(0xFFF5F2ED)
internal val CreamFocused = Color(0xFFFFF5E6)
internal val Muted = Color(0xFFD6D9DF)
internal val CardShape = RoundedCornerShape(12.dp)

@Composable
fun HappyTvApp(store: PhotoStore, onExit: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Night)) {
        val density = designDensity(constraints.maxWidth, constraints.maxHeight)
        CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 1f)) {
            var open by rememberSaveable { mutableStateOf<String?>(null) }
            var lastCard by rememberSaveable { mutableStateOf(HomeCard.VIDEO.name) }
            var lastPhoto by rememberSaveable { mutableStateOf<String?>(null) }
            // 刻意不保存：App 被系統重開時，不會自己開始接收照片。
            var importing by remember { mutableStateOf(false) }
            val card = HomeCard.fromName(open)
            val photo = open?.removePrefix(PHOTO)?.takeIf { id -> store.album.photos.any { it.id == id } }
            val inAlbum = open == ALBUM || (card == null && open != null)
            val back: () -> Unit = {
                when {
                    importing -> importing = false
                    photo != null -> open = ALBUM
                    inAlbum -> open = HomeCard.SETTINGS.name
                    else -> open = null
                }
            }

            BackHandler(enabled = open != null) { back() }
            if (photo == null) Backdrop(store, playing = open == null)
            when {
                importing -> ImportScreen(store, back)
                photo != null -> PhotoScreen(store, photo, back)
                inAlbum -> PhotosScreen(
                    store, lastPhoto,
                    onImport = { lastPhoto = null; importing = true },
                    onPhoto = { lastPhoto = it; open = PHOTO + it },
                    onBack = back,
                )
                card == null -> HomeScreen(
                    lastCard = HomeCard.fromName(lastCard) ?: HomeCard.VIDEO,
                    onFocused = { lastCard = it.name },
                    onOpen = { lastCard = it.name; open = it.name },
                )
                card == HomeCard.SETTINGS -> SettingsScreen(
                    onBack = back, onPhotos = { lastPhoto = null; open = ALBUM }, onExit = onExit,
                )
                else -> DemoScreen(card, onBack = back)
            }
        }
    }
}

private const val ALBUM = "album"
private const val PHOTO = "photo:"

/** 原創風景：暮色山丘與橘子樹。只有靜態圖形，尺寸不變時不重新計算。 */
@Composable
internal fun Landscape(visible: Boolean) {
    if (!visible) return
    Spacer(
        Modifier.fillMaxSize().drawWithCache {
            val w = size.width
            val h = size.height
            fun hill(y0: Float, c1: Float, c2: Float, y1: Float) = Path().apply {
                moveTo(0f, h * y0)
                cubicTo(w * .3f, h * c1, w * .62f, h * c2, w, h * y1)
                lineTo(w, h)
                lineTo(0f, h)
                close()
            }
            val sky = Brush.verticalGradient(
                0f to Color(0xFF2A2A2E), .30f to Color(0xFF8A5B3A), .62f to Color(0xFFF0B25C),
                endY = h,
            )
            val sun = Offset(w * .60f, h * .47f)
            val halo = Brush.radialGradient(
                listOf(Color(0x99FFE0A0), Color.Transparent), center = sun, radius = h * .42f,
            )
            val far = hill(.55f, .42f, .60f, .46f)
            val middle = hill(.60f, .66f, .50f, .62f)
            val near = hill(.74f, .60f, .72f, .64f)
            val trunk = Path().apply {
                moveTo(w * .795f, h * .70f)
                cubicTo(w * .808f, h * .60f, w * .806f, h * .50f, w * .800f, h * .40f)
                lineTo(w * .822f, h * .40f)
                cubicTo(w * .820f, h * .50f, w * .822f, h * .60f, w * .838f, h * .70f)
                close()
            }
            val crown = listOf(
                Triple(.735f, .36f, .105f), Triple(.785f, .25f, .125f), Triple(.850f, .24f, .125f),
                Triple(.895f, .35f, .110f), Triple(.815f, .37f, .125f),
            )
            val fruit = listOf(
                .715f to .36f, .748f to .29f, .758f to .42f, .785f to .19f, .800f to .33f,
                .826f to .43f, .842f to .20f, .855f to .34f, .884f to .27f, .905f to .39f,
            )
            onDrawBehind {
                drawRect(sky)
                drawRect(halo)
                drawCircle(Color(0xFFFFE9BF), radius = h * .045f, center = sun)
                drawPath(far, Color(0xFF6B5A4C))
                drawPath(middle, Color(0xFF3D4A35))
                drawPath(trunk, Color(0xFF3A2A1E))
                drawPath(near, Color(0xFF22301F))
                crown.forEach { (x, y, r) ->
                    drawCircle(Color(0xFF26391F), h * r, Offset(w * x, h * y))
                }
                crown.forEach { (x, y, r) ->
                    drawCircle(Color(0xFF35502A), h * r * .72f, Offset(w * x - h * .02f, h * y - h * .02f))
                }
                fruit.forEach { (x, y) ->
                    drawCircle(Color(0xFFF29A3A), h * .014f, Offset(w * x, h * y))
                }
            }
        },
    )
}

/** 960x540 的設計畫面，置中放在任何比例的螢幕上。 */
@Composable
internal fun Stage(content: @Composable BoxScope.() -> Unit) {
    Box(Modifier.fillMaxSize(), Alignment.Center) {
        Box(Modifier.requiredSize(960.dp, 540.dp), content = content)
    }
}

/**
 * 等第一格畫面完成再取得焦點。太早取得時，按鈕還沒開始監聽焦點變化，
 * 會變成「已選取，但沒有亮框」。
 */
@Composable
internal fun InitialFocus(target: FocusRequester) {
    LaunchedEffect(target) {
        withFrameNanos { }
        target.requestFocus()
    }
}

@Composable
internal fun HomeScreen(
    lastCard: HomeCard,
    onFocused: (HomeCard) -> Unit,
    onOpen: (HomeCard) -> Unit,
) {
    val requesters = remember { HomeCard.entries.associateWith { FocusRequester() } }
    val initial = remember { lastCard }
    InitialFocus(requesters.getValue(initial))

    Stage {
        Row(
            Modifier.offset(56.dp, 38.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Label("幸福電視", 16.sp, FontWeight.SemiBold)
            Label("HAPPY TV", 9.sp, FontWeight.Medium, Muted)
        }
        Clock(Modifier.offset(56.dp, 76.dp))
        Row(
            Modifier.offset(56.dp, 380.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            HomeCard.entries.forEach { card ->
                TvButton(
                    onClick = { onOpen(card) },
                    modifier = Modifier
                        .size(131.dp, 90.dp)
                        .focusRequester(requesters.getValue(card))
                        .onFocusChanged { if (it.isFocused) onFocused(card) },
                ) {
                    Row(
                        Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CardIcon(card, Modifier.size(29.dp))
                        Label(card.title, 17.sp, FontWeight.SemiBold, LocalContentColor.current)
                    }
                }
            }
        }
        Label("階段 A2・測試版", 11.sp, color = Muted, modifier = Modifier.offset(56.dp, 486.dp))
    }
}

@Composable
internal fun Clock(modifier: Modifier = Modifier) {
    val owner = LocalLifecycleOwner.current
    val now by produceState(LocalDateTime.now(), owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = LocalDateTime.now()
                delay(clockDelayMillis(System.currentTimeMillis()))
            }
        }
    }
    Column(modifier) {
        Label(clockText(now), 56.sp, FontWeight.Medium)
        Label(dateText(now), 16.sp, color = Muted)
    }
}

@Composable
private fun DemoScreen(card: HomeCard, onBack: () -> Unit) {
    val back = remember { FocusRequester() }
    InitialFocus(back)
    Stage {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 56.dp, vertical = 27.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Label("示範頁面", 18.sp, FontWeight.SemiBold, Amber)
            Label(card.title, 52.sp, FontWeight.SemiBold)
            Label(card.about, 22.sp, color = Muted)
            Label("目前沒有實際功能。", 22.sp, color = Muted)
            Spacer(Modifier.height(28.dp))
            TextButton("返回首頁", onBack, Modifier.focusRequester(back))
        }
    }
}

@Composable
private fun SettingsScreen(onBack: () -> Unit, onPhotos: () -> Unit, onExit: () -> Unit) {
    val back = remember { FocusRequester() }
    val context = LocalContext.current
    val picker = remember { filePickerText(context) }
    var lastKey by remember { mutableStateOf("請按遙控器任一按鍵") }
    InitialFocus(back)

    Box(
        Modifier
            .fillMaxSize()
            // 只記錄、不攔截，方向鍵與返回鍵照常運作。
            .onPreviewKeyEvent { event ->
                val key = event.nativeKeyEvent
                if (key.action == KeyEvent.ACTION_DOWN) {
                    val name = KeyEvent.keyCodeToString(key.keyCode).removePrefix("KEYCODE_")
                    lastKey = "$name（代碼 ${key.keyCode}，連續 ${key.repeatCount}）"
                }
                false
            }
            .background(Night.copy(alpha = .72f))
            // 最外圍的線：四邊都看得到，代表畫面沒有被電視裁切。
            .border(2.dp, Amber),
        Alignment.Center,
    ) {
        Column(
            Modifier.requiredSize(960.dp, 540.dp).padding(horizontal = 56.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Label("設定與測試", 40.sp, FontWeight.SemiBold)
            Info("版本", "${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）")
            Info("裝置", "${Build.MODEL}，Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）")
            Info("畫面", displayText())
            Info("按鍵測試", lastKey)
            Info("檔案選擇器", picker)
            Label(
                "請確認畫面最外圍四邊都看得到黃線。主畫面鍵由系統處理，這裡不會顯示。",
                17.sp,
                color = Muted,
            )
            Spacer(Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                TextButton("返回首頁", onBack, Modifier.focusRequester(back))
                TextButton("照片與輪播", onPhotos)
                TextButton("離開幸福電視", onExit)
            }
        }
    }
}

@Composable
private fun displayText(): String {
    val view = LocalView.current
    val mode = view.display?.mode
    val output = mode?.let {
        "輸出 ${it.physicalWidth}×${it.physicalHeight}，${"%.0f".format(it.refreshRate)} Hz"
    } ?: "輸出未知"
    return "App ${view.width}×${view.height}；$output"
}

@Composable
private fun Info(name: String, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        Label(name, 21.sp, FontWeight.SemiBold, Amber)
        Label(value, 21.sp)
    }
}

@Composable
internal fun TextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: TextUnit = 22.sp,
) {
    TvButton(onClick, modifier) {
        Box(Modifier.padding(horizontal = 26.dp, vertical = 14.dp), Alignment.Center) {
            Label(text, size, FontWeight.SemiBold, LocalContentColor.current)
        }
    }
}

/**
 * 遙控器按鈕。外觀直接取決於焦點狀態（同步更新），
 * 避免「已選取但沒有亮框」；沒有焦點時一定不會顯示框。
 */
@Composable
internal fun TvButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.04f else 1f, tween(120), label = "focus")
    Box(
        modifier
            .zIndex(if (focused) 1f else 0f)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .background(if (focused) PanelFocused else Panel, CardShape)
            .border(2.dp, if (focused) Amber else Color.Transparent, CardShape)
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = null, indication = null, onClick = onClick),
    ) {
        CompositionLocalProvider(LocalContentColor provides if (focused) CreamFocused else Cream) {
            content()
        }
    }
}

@Composable
internal fun Label(
    text: String,
    size: TextUnit,
    weight: FontWeight = FontWeight.Normal,
    color: Color = Cream,
    modifier: Modifier = Modifier,
) = Text(text = text, modifier = modifier, fontSize = size, fontWeight = weight, color = color)

/** 自行繪製的單色線條圖示，不使用任何品牌圖案。座標以 24x24 為準。 */
@Composable
private fun CardIcon(card: HomeCard, modifier: Modifier) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val u = size.width / 24f
        val line = Stroke(1.5f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun at(x: Float, y: Float) = Offset(x * u, y * u)
        fun shape(close: Boolean, vararg p: Pair<Float, Float>) {
            val path = Path()
            p.forEachIndexed { i, (x, y) ->
                if (i == 0) path.moveTo(x * u, y * u) else path.lineTo(x * u, y * u)
            }
            if (close) path.close()
            drawPath(path, color, style = line)
        }
        fun ring(x: Float, y: Float, r: Float) = drawCircle(color, r * u, at(x, y), style = line)
        when (card) {
            HomeCard.VIDEO -> {
                shape(true, 3f to 5f, 21f to 5f, 21f to 19f, 3f to 19f)
                shape(true, 10f to 9f, 15f to 12f, 10f to 15f)
            }
            HomeCard.MUSIC -> {
                ring(6.5f, 18f, 2.5f)
                ring(17.5f, 16f, 2.5f)
                shape(false, 9f to 18f, 9f to 6f, 20f to 4f, 20f to 16f)
            }
            HomeCard.FAMILY -> {
                shape(false, 3f to 11f, 12f to 4f, 21f to 11f)
                shape(false, 5.5f to 10f, 5.5f to 20f, 18.5f to 20f, 18.5f to 10f)
                shape(false, 10f to 20f, 10f to 14f, 14f to 14f, 14f to 20f)
            }
            HomeCard.PETS -> {
                ring(5f, 11f, 1.8f)
                ring(9.5f, 6.5f, 1.8f)
                ring(14.5f, 6.5f, 1.8f)
                ring(19f, 11f, 1.8f)
                ring(12f, 15.5f, 4f)
            }
            HomeCard.GAMES -> {
                shape(true, 6f to 7f, 18f to 7f, 22f to 17f, 18f to 18f, 15f to 15f, 9f to 15f, 6f to 18f, 2f to 17f)
                shape(false, 8f to 9.5f, 8f to 12.5f)
                shape(false, 6.5f to 11f, 9.5f to 11f)
                ring(16f, 11f, .7f)
            }
            HomeCard.SETTINGS -> {
                listOf(6f to 9f, 12f to 15f, 18f to 8f).forEach { (y, x) ->
                    shape(false, 3f to y, x - 2f to y)
                    ring(x, y, 2f)
                    shape(false, x + 2f to y, 21f to y)
                }
            }
        }
    }
}
