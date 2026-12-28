package io.github.oscar71242spec.happytv

import android.os.Build
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import java.time.LocalDateTime
import kotlinx.coroutines.delay

private val Night = Color(0xFF0B1424)
private val Panel = Color(0xE61A2740)
private val PanelFocused = Color(0xFF2C3D5C)
private val Amber = Color(0xFFFFB547)
private val Cream = Color(0xFFF5EEE3)
private val Muted = Color(0xFFC3C9D4)
private val CardShape = RoundedCornerShape(14.dp)

@Composable
fun HappyTvApp(onExit: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Night)) {
        val density = designDensity(constraints.maxWidth, constraints.maxHeight)
        CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 1f)) {
            var open by rememberSaveable { mutableStateOf<String?>(null) }
            var lastCard by rememberSaveable { mutableStateOf(HomeCard.VIDEO.name) }
            val card = HomeCard.fromName(open)

            BackHandler(enabled = card != null) { open = null }
            Landscape()
            when (card) {
                null -> HomeScreen(
                    lastCard = HomeCard.fromName(lastCard) ?: HomeCard.VIDEO,
                    onFocused = { lastCard = it.name },
                    onOpen = { lastCard = it.name; open = it.name },
                )
                HomeCard.SETTINGS -> SettingsScreen(onBack = { open = null }, onExit = onExit)
                else -> DemoScreen(card, onBack = { open = null })
            }
        }
    }
}

/** 原創風景：只有靜態圖形，尺寸不變時不重新計算。 */
@Composable
private fun Landscape() {
    Spacer(
        Modifier.fillMaxSize().drawWithCache {
            fun ridge(vararg points: Pair<Float, Float>) = Path().apply {
                moveTo(0f, size.height)
                points.forEach { (x, y) -> lineTo(x * size.width, y * size.height) }
                lineTo(size.width, size.height)
                close()
            }
            val sky = Brush.verticalGradient(
                listOf(Color(0xFF0B1424), Color(0xFF22355A), Color(0xFF7A5A55)),
            )
            val far = ridge(
                0f to .60f, .14f to .46f, .27f to .57f, .43f to .38f, .58f to .55f,
                .74f to .42f, .88f to .54f, 1f to .47f,
            )
            val near = ridge(
                0f to .72f, .18f to .62f, .36f to .72f, .55f to .60f, .78f to .71f, 1f to .61f,
            )
            onDrawBehind {
                drawRect(sky)
                drawCircle(
                    Color(0xFFFFD9A0),
                    radius = size.height * .045f,
                    center = Offset(size.width * .74f, size.height * .22f),
                )
                drawPath(far, Color(0xFF2B3B5C))
                drawPath(near, Color(0xFF14203A))
            }
        },
    )
}

@Composable
private fun HomeScreen(
    lastCard: HomeCard,
    onFocused: (HomeCard) -> Unit,
    onOpen: (HomeCard) -> Unit,
) {
    val requesters = remember { HomeCard.entries.associateWith { FocusRequester() } }
    val initial = remember { lastCard }
    LaunchedEffect(Unit) { requesters.getValue(initial).requestFocus() }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 27.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Clock()
        Column {
            Label("幸福電視", 26.sp, FontWeight.SemiBold)
            Label("測試版：卡片內容皆為示範", 15.sp, color = Muted)
            Spacer(Modifier.height(16.dp))
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                HomeCard.entries.forEach { card ->
                    TvButton(
                        onClick = { onOpen(card) },
                        modifier = Modifier
                            .weight(1f)
                            .height(150.dp)
                            .focusRequester(requesters.getValue(card))
                            .onFocusChanged { if (it.isFocused) onFocused(card) },
                    ) {
                        Column(
                            Modifier.fillMaxSize().padding(16.dp),
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Label(card.mark, 34.sp, color = Amber)
                            Label(card.title, 24.sp, FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Clock() {
    val owner = LocalLifecycleOwner.current
    val now by produceState(LocalDateTime.now(), owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = LocalDateTime.now()
                delay(clockDelayMillis(System.currentTimeMillis()))
            }
        }
    }
    Column {
        Label(clockText(now), 64.sp, FontWeight.Light)
        Label(dateText(now), 20.sp, color = Muted)
    }
}

@Composable
private fun DemoScreen(card: HomeCard, onBack: () -> Unit) {
    val back = remember { FocusRequester() }
    LaunchedEffect(Unit) { back.requestFocus() }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 27.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Label("示範頁面", 18.sp, FontWeight.SemiBold, Amber)
        Label("${card.mark} ${card.title}", 52.sp, FontWeight.SemiBold)
        Label(card.about, 22.sp, color = Muted)
        Label("目前沒有實際功能。", 22.sp, color = Muted)
        Spacer(Modifier.height(28.dp))
        TextButton("返回首頁", onBack, Modifier.focusRequester(back))
    }
}

@Composable
private fun SettingsScreen(onBack: () -> Unit, onExit: () -> Unit) {
    val back = remember { FocusRequester() }
    var lastKey by remember { mutableStateOf("請按遙控器任一按鍵") }
    LaunchedEffect(Unit) { back.requestFocus() }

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
    ) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 27.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Label("設定與測試", 40.sp, FontWeight.SemiBold)
            Info("版本", "${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）")
            Info("裝置", "${Build.MODEL}，Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）")
            Info("畫面", displayText())
            Info("按鍵測試", lastKey)
            Label(
                "請確認畫面最外圍四邊都看得到黃線。主畫面鍵由系統處理，這裡不會顯示。",
                17.sp,
                color = Muted,
            )
            Spacer(Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                TextButton("返回首頁", onBack, Modifier.focusRequester(back))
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
private fun TextButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    TvButton(onClick, modifier) {
        Box(Modifier.padding(horizontal = 26.dp, vertical = 14.dp), Alignment.Center) {
            Label(text, 22.sp, FontWeight.SemiBold)
        }
    }
}

@Composable
private fun TvButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = ClickableSurfaceDefaults.shape(CardShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Panel,
            contentColor = Cream,
            focusedContainerColor = PanelFocused,
            focusedContentColor = Cream,
            pressedContainerColor = PanelFocused,
            pressedContentColor = Cream,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f),
        border = ClickableSurfaceDefaults.border(
            focusedBorder = Border(BorderStroke(4.dp, Amber), shape = CardShape),
        ),
    ) { content() }
}

@Composable
private fun Label(
    text: String,
    size: TextUnit,
    weight: FontWeight = FontWeight.Normal,
    color: Color = Cream,
) = Text(text = text, fontSize = size, fontWeight = weight, color = color)
