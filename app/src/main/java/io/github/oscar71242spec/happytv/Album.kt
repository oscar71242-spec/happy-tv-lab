package io.github.oscar71242spec.happytv

enum class Place(val title: String) { CENTER("置中"), LEFT("偏左"), RIGHT("偏右") }

data class Photo(val id: String, val place: Place = Place.CENTER)

/** 相簿設定。只含隨機編號，不含原始檔名或拍攝資訊。 */
data class Album(
    val photos: List<Photo> = emptyList(),
    val main: String? = null,
    val seconds: Int = 0,
    val fade: Boolean = true,
) {
    fun add(id: String, place: Place = Place.CENTER) = copy(photos = photos + Photo(id, place), main = main ?: id)

    fun remove(id: String): Album {
        val left = photos.filter { it.id != id }
        return copy(photos = left, main = if (main == id) left.firstOrNull()?.id else main)
    }

    fun move(id: String) = copy(photos = photos.map {
        if (it.id == id) it.copy(place = Place.entries[(it.place.ordinal + 1) % Place.entries.size]) else it
    })

    fun nextInterval() = copy(seconds = INTERVALS[(INTERVALS.indexOf(seconds) + 1) % INTERVALS.size])

    /** 從某張之後開始的完整一輪；不包含目前這張。 */
    fun after(id: String?): List<Photo> {
        val i = photos.indexOfFirst { it.id == id }
        return if (i < 0) photos else photos.drop(i + 1) + photos.take(i)
    }

    /** 開機時的順序：先顯示預設照片，讀不到才試其他張。 */
    fun fromMain(): List<Photo> = photos.filter { it.id == main } + after(main)

    fun encode(): String = buildString {
        append("happytv-album 1\nmain ${main ?: "-"}\nseconds $seconds\nfade $fade\n")
        photos.forEach { append("photo ${it.id} ${it.place.name}\n") }
        append("end ${photos.size}\n")
    }

    companion object {
        const val MAX = 20
        val INTERVALS = listOf(0, 30, 60, 300)
        private val ID = Regex("[0-9a-f]{32}")

        fun isId(text: String) = ID.matches(text)

        /**
         * 不存在的照片會略過；存在但索引沒有的照片一律保留在最後面。
         * 索引損壞、寫到一半或遺失，都不會因此少掉照片。
         */
        fun decode(text: String?, files: List<String>): Album {
            val lines = text?.lines().orEmpty()
            val ids = files.filter(::isId).distinct()
            val known = lines.map { it.split(" ") }.filter { it.size == 3 && it[0] == "photo" && it[1] in ids }
                .map { p -> Photo(p[1], Place.entries.firstOrNull { it.name == p[2] } ?: Place.CENTER) }
                .distinctBy { it.id }
            val photos = known + (ids - known.map { it.id }.toSet()).map { Photo(it) }
            fun value(key: String) = lines.firstOrNull { it.startsWith("$key ") }?.substringAfter(' ')
            return Album(
                photos = photos,
                main = value("main")?.takeIf { m -> photos.any { it.id == m } } ?: photos.firstOrNull()?.id,
                seconds = value("seconds")?.toIntOrNull()?.takeIf { it in INTERVALS } ?: 0,
                fade = value("fade") != "false",
            )
        }
    }
}

fun intervalText(seconds: Int) = when (seconds) {
    0 -> "關"
    30 -> "30 秒"
    else -> "${seconds / 60} 分鐘"
}

/** 直式照片置中會裁掉大半，臉容易落到卡片後面，所以預設靠右完整顯示。 */
fun defaultPlace(width: Int, height: Int) = if (height > width) Place.RIGHT else Place.CENTER

/** 照片縮到 1920x1080 以內，不放大。 */
fun fitWithin(width: Int, height: Int, maxWidth: Int = 1920, maxHeight: Int = 1080): Pair<Int, Int> {
    val scale = minOf(1.0, maxWidth.toDouble() / width, maxHeight.toDouble() / height)
    return maxOf(1, (width * scale).toInt()) to maxOf(1, (height * scale).toInt())
}

data class Frame(val left: Float, val top: Float, val width: Float, val height: Float)

/**
 * 照片在畫面上的位置。
 * 置中：填滿畫面，較窄的照片會裁掉上下，並保留較多上方（臉通常在上面）。
 * 偏左、偏右：較窄的照片完整顯示高度並靠邊；較寬的照片則顯示左側或右側。
 */
fun placePhoto(imageW: Int, imageH: Int, boxW: Float, boxH: Float, place: Place): Frame {
    val byHeight = boxH / imageH
    val cover = maxOf(boxW / imageW, byHeight)
    val scale = if (place == Place.CENTER) cover else byHeight
    val w = imageW * scale
    val h = imageH * scale
    val narrow = w < boxW
    val left = when (place) {
        Place.CENTER -> (boxW - w) / 2
        Place.LEFT -> 0f
        Place.RIGHT -> boxW - w
    }
    // 較寬的照片「偏左」代表把主體往左移，也就是顯示照片右側。
    val shifted = if (!narrow && place == Place.LEFT) boxW - w else if (!narrow && place == Place.RIGHT) 0f else left
    return Frame(shifted, (boxH - h) * .3f, w, h)
}
