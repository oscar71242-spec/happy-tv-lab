package io.github.oscar71242spec.happytv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumTest {
    private val a = "a".repeat(32)
    private val b = "b".repeat(32)
    private val c = "c".repeat(32)
    private val album = Album().add(a).add(b).add(c)

    @Test fun firstPhotoBecomesMainAndDeleteMovesIt() {
        assertEquals(a, album.main)
        assertEquals(b, album.remove(a).main)
        assertEquals(a, album.remove(b).main)
        assertNull(Album().add(a).remove(a).main)
    }

    @Test fun saveAndLoadKeepsEverything() {
        val saved = album.move(b).copy(main = c, seconds = 60, fade = false)
        assertEquals(saved, Album.decode(saved.encode(), listOf(c, b, a)))
    }

    @Test fun missingFilesAreDropped() {
        val loaded = Album.decode(album.encode(), listOf(b))
        assertEquals(listOf(Photo(b)), loaded.photos)
        assertEquals(b, loaded.main)
    }

    @Test fun damagedIndexIsRebuiltFromFiles() {
        for (text in listOf(null, "", "garbage", "happytv-album 9\nseconds 7")) {
            val loaded = Album.decode(text, listOf(a, b, "../../evil", "x"))
            assertEquals(listOf(a, b), loaded.photos.map { it.id })
            assertEquals(0, loaded.seconds)
        }
    }

    @Test fun truncatedIndexNeverLosesPhotos() {
        val text = album.move(b).encode()
        for (n in 0..text.length) {
            val loaded = Album.decode(text.take(n), listOf(a, b, c))
            assertEquals("截斷在 $n", setOf(a, b, c), loaded.photos.map { it.id }.toSet())
            assertEquals(3, loaded.photos.size)
            assertTrue(loaded.main in setOf(a, b, c))
        }
    }

    @Test fun unexpectedNamesNeverEnterTheAlbum() {
        val text = "happytv-album 1\nmain ../x\nphoto ../../evil CENTER\nphoto $a NOWHERE\nphoto $a LEFT\n"
        assertEquals(listOf(Photo(a)), Album.decode(text, listOf(a, "../../evil")).photos)
    }

    @Test fun slideshowVisitsEveryPhotoAndSkipsCurrent() {
        assertEquals(listOf(c, a), album.after(b).map { it.id })
        assertEquals(listOf(b, c, a), album.copy(main = b).fromMain().map { it.id })
        assertEquals(3, album.after("gone").size)
        assertTrue(Album().fromMain().isEmpty())
    }

    @Test fun portraitPhotosStartOnTheRight() {
        assertEquals(Place.RIGHT, defaultPlace(810, 1080))
        assertEquals(Place.CENTER, defaultPlace(1440, 1080))
        assertEquals(Place.CENTER, defaultPlace(1080, 1080))
        assertEquals(Photo(a, Place.RIGHT), Album().add(a, Place.RIGHT).photos.single())
    }

    @Test fun intervalsCycle() {
        val seen = generateSequence(album) { it.nextInterval() }.take(5).map { intervalText(it.seconds) }.toList()
        assertEquals(listOf("關", "30 秒", "1 分鐘", "5 分鐘", "關"), seen)
    }

    @Test fun photosShrinkButNeverGrow() {
        assertEquals(1440 to 1080, fitWithin(4032, 3024))
        assertEquals(810 to 1080, fitWithin(3024, 4032))
        assertEquals(640 to 480, fitWithin(640, 480))
        assertEquals(1920 to 1, fitWithin(60_000, 1))
    }

    @Test fun centerFillsAndSidesKeepWholeHeight() {
        val center = placePhoto(1440, 1080, 1920f, 1080f, Place.CENTER)
        assertEquals(-108f, center.top, .01f)
        assertEquals(listOf(0f, 1920f, 1440f), listOf(center.left, center.width, center.height))
        assertEquals(Frame(0f, 0f, 1440f, 1080f), placePhoto(1440, 1080, 1920f, 1080f, Place.LEFT))
        assertEquals(Frame(480f, 0f, 1440f, 1080f), placePhoto(1440, 1080, 1920f, 1080f, Place.RIGHT))
        for (p in Place.entries) assertEquals(Frame(0f, 0f, 1920f, 1080f), placePhoto(1920, 1080, 1920f, 1080f, p))
    }
}
