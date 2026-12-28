package io.github.oscar71242spec.happytv

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class HomeCard(val title: String, val mark: String, val about: String) {
    VIDEO("影音", "▶", "未來放置已安裝影音 App 的捷徑。"),
    MUSIC("音樂", "♪", "未來放置音樂與背景聲音。"),
    FAMILY("家庭", "⌂", "未來放置家庭留言與行程。"),
    PETS("寵物", "♥", "未來放置寵物的照片與回憶。"),
    GAMES("遊戲", "◆", "未來放置遊戲入口。"),
    SETTINGS("設定", "≡", "");

    companion object {
        /** 還原上次畫面；內容不明時回到首頁，不會當機。 */
        fun fromName(name: String?): HomeCard? = entries.firstOrNull { it.name == name }
    }
}

private val timeFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.TAIWAN)
private val dateFormat = DateTimeFormatter.ofPattern("M月d日 EEEE", Locale.TAIWAN)

fun clockText(now: LocalDateTime): String = now.format(timeFormat)
fun dateText(now: LocalDateTime): String = now.format(dateFormat)

/** 距離下一次檢查時鐘的毫秒數：對齊整分，但最久 10 秒檢查一次，以便跟上校時與喚醒。 */
fun clockDelayMillis(epochMillis: Long): Long =
    (60_000L - Math.floorMod(epochMillis, 60_000L)).coerceIn(1L, 10_000L)

/** 以 960x540 為設計基準換算密度，讓不同解析度的電視版面一致。 */
fun designDensity(widthPx: Int, heightPx: Int): Float =
    minOf(widthPx / 960f, heightPx / 540f).coerceAtLeast(0.5f)
