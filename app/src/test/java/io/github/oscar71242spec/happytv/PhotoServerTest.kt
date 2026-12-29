package io.github.oscar71242spec.happytv

import java.io.File
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PhotoServerTest {
    private val local = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)) as Inet4Address
    private val dir: File = Files.createTempDirectory("happytv").toFile()
    private val reason = AtomicReference<CloseReason>()
    private val received = mutableListOf<ByteArray>()
    private var server: PhotoServer? = null
    private val small = ServerLimits(maxBytes = 1000, minFreeBytes = 0, readMillis = 1000)

    private fun open(limits: ServerLimits = small, save: (File) -> SaveResult = {
        synchronized(received) { received += it.readBytes() }
        SaveResult.SAVED
    }) = PhotoServer(local, 8, dir, save, {}, { r, _ -> reason.set(r) }, limits).also { it.start(); server = it }

    @After fun cleanUp() {
        server?.close()
        dir.deleteRecursively()
    }

    private val PhotoServer.host get() = link.substringAfter("//").substringBefore("/")
    private val PhotoServer.port get() = host.substringAfter(":").toInt()
    private val PhotoServer.token get() = link.substringAfter("#")

    private fun exchange(s: PhotoServer, raw: ByteArray): String = Socket(local, s.port).use {
        it.soTimeout = 5000
        it.getOutputStream().apply { write(raw); flush() }
        runCatching { it.getInputStream().readBytes().decodeToString() }.getOrDefault("")
    }

    private fun post(
        s: PhotoServer, path: String = "/photo", body: ByteArray = "photo".toByteArray(),
        host: String = s.host, origin: String? = "http://${s.host}", token: String? = s.token,
        length: String? = body.size.toString(), extra: String = "",
    ): String {
        val head = buildString {
            append("POST $path HTTP/1.1\r\nHost: $host\r\n")
            origin?.let { append("Origin: $it\r\n") }
            token?.let { append("X-Happy-Token: $it\r\n") }
            length?.let { append("Content-Length: $it\r\n") }
            append(extra).append("\r\n")
        }
        return exchange(s, head.toByteArray() + body)
    }

    private fun status(reply: String) = reply.split(" ").getOrNull(1)?.toIntOrNull()

    private fun waitClosed(s: PhotoServer) {
        repeat(100) { if (!s.isClosed) Thread.sleep(50) }
        assertTrue(s.isClosed)
        // 不只看內部狀態，2 秒內連線埠必須真的拒絕連線。
        repeat(20) {
            try {
                Socket(local, s.port).close()
            } catch (_: ConnectException) {
                return
            }
            Thread.sleep(100)
        }
        fail("連線埠仍然開著")
    }

    private fun waitNoTemp() {
        repeat(60) { if (dir.list()!!.isNotEmpty()) Thread.sleep(50) }
        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test fun photoIsReceivedAndTempFileRemoved() {
        val s = open()
        assertEquals(200, status(post(s)))
        assertEquals("photo", received.single().decodeToString())
        waitNoTemp()
        assertFalse(s.isClosed)
    }

    @Test fun codeIsLongRandomAndOnlyInFragment() {
        val s = open()
        assertTrue(s.token.matches(Regex("[A-Za-z0-9_-]{22}")))
        val other = PhotoServer(local, 8, dir, { SaveResult.SAVED }, {}, { _, _ -> }, small).also { it.start() }
        assertFalse(s.token == other.token)
        other.close()
        val page = exchange(s, "GET / HTTP/1.1\r\nHost: ${s.host}\r\n\r\n".toByteArray())
        assertEquals(200, status(page))
        assertFalse(s.token in page)
        assertTrue("default-src 'none'" in page)
        assertFalse(Regex("(src|href)=|https?://").containsMatchIn(page.substringAfter("\r\n\r\n")))
    }

    @Test fun wrongTokenOriginOrHostIsRefused() {
        val s = open(small.copy(maxErrors = 100))
        val bad = listOf(
            post(s, token = null), post(s, token = ""), post(s, token = "x".repeat(22)), post(s, token = s.token + "x"),
            post(s, origin = null), post(s, origin = "null"), post(s, origin = "http://evil.example"),
            post(s, host = "evil.example"), post(s, host = "localhost:${s.port}"),
            post(s, "/done", token = "wrong"),
        )
        assertEquals(List(bad.size) { 403 }, bad.map(::status))
        assertTrue(received.isEmpty())
        assertFalse(s.isClosed)
    }

    @Test fun repeatedWrongCodesCloseTheServer() {
        val s = open()
        repeat(5) { post(s, token = "wrong") }
        waitClosed(s)
        assertEquals(CloseReason.TOO_MANY_ERRORS, reason.get())
    }

    @Test fun doneRevokesTheCodeAndClosesThePort() {
        val s = open()
        post(s)
        assertEquals(200, status(post(s, "/done", ByteArray(0))))
        waitClosed(s)
        assertEquals(CloseReason.DONE, reason.get())
    }

    @Test fun leavingClosesThePortAndActiveUpload() {
        val s = open()
        val socket = Socket(local, s.port)
        socket.getOutputStream().write(
            "POST /photo HTTP/1.1\r\nHost: ${s.host}\r\nOrigin: http://${s.host}\r\nX-Happy-Token: ${s.token}\r\nContent-Length: 900\r\n\r\nabc".toByteArray(),
        )
        Thread.sleep(200)
        assertEquals(1, dir.list()!!.size)
        s.close()
        waitClosed(s)
        waitNoTemp()
        assertTrue(received.isEmpty())
        socket.close()
    }

    @Test fun sessionTimesOut() {
        val s = open(small.copy(sessionMillis = 400))
        waitClosed(s)
        assertEquals(CloseReason.TIMEOUT, reason.get())
    }

    @Test fun tooLargeOrUnclearSizeIsRefusedBeforeReading() {
        val s = open()
        assertEquals(413, status(post(s, length = "1001")))
        assertEquals(411, status(post(s, length = null)))
        assertEquals(411, status(post(s, length = "-5")))
        assertEquals(411, status(post(s, length = "99999999999999999999")))
        assertEquals(411, status(post(s, extra = "Transfer-Encoding: chunked\r\n")))
        assertEquals(415, status(post(s, body = ByteArray(0))))
        assertTrue(received.isEmpty())
    }

    @Test fun interruptedUploadIsNotSaved() {
        val s = open()
        Socket(local, s.port).use {
            it.getOutputStream().write(
                "POST /photo HTTP/1.1\r\nHost: ${s.host}\r\nOrigin: http://${s.host}\r\nX-Happy-Token: ${s.token}\r\nContent-Length: 900\r\n\r\nabc".toByteArray(),
            )
        }
        waitNoTemp()
        assertTrue(received.isEmpty())
        assertEquals(200, status(post(s)))
    }

    @Test fun slowUploadIsCutOff() {
        val s = open(small.copy(requestMillis = 500, readMillis = 5000))
        val began = System.nanoTime()
        Socket(local, s.port).use {
            it.soTimeout = 5000
            it.getOutputStream().write("GET / HT".toByteArray())
            runCatching { it.getInputStream().readBytes() }
        }
        assertTrue(System.nanoTime() - began < 3_000_000_000)
    }

    @Test fun lowSpaceIsReported() {
        val s = open(small.copy(minFreeBytes = Long.MAX_VALUE / 2))
        assertEquals(507, status(post(s)))
        assertTrue(received.isEmpty())
    }

    @Test fun photoCountIsLimited() {
        val s = open(small.copy(maxPhotos = 2))
        assertEquals(listOf(200, 200, 409), List(3) { status(post(s)) })
    }

    @Test fun rejectedPictureDoesNotCount() {
        val s = open(small.copy(maxPhotos = 1), save = { SaveResult.UNSUPPORTED })
        assertEquals(listOf(415, 415), List(2) { status(post(s)) })
        waitNoTemp()
    }

    @Test fun fileNamesFromThePhoneAreNeverUsed() {
        val names = mutableListOf<File>()
        val s = open(small.copy(maxErrors = 100), save = { names += it; SaveResult.SAVED })
        assertEquals(404, status(post(s, "/photo/../../evil.jpg")))
        assertEquals(200, status(post(s, extra = "Content-Disposition: attachment; filename=\"../../evil.jpg\"\r\n")))
        assertEquals(dir.canonicalFile, names.single().canonicalFile.parentFile)
        assertFalse("evil" in names.single().name)
    }

    @Test fun manyConnectionsAreLimitedAndServerRecovers() {
        val gate = CountDownLatch(1)
        val active = AtomicInteger()
        val most = AtomicInteger()
        val s = open(save = {
            most.accumulateAndGet(active.incrementAndGet(), ::maxOf)
            gate.await(5, TimeUnit.SECONDS)
            active.decrementAndGet()
            SaveResult.SAVED
        })
        val results = java.util.Collections.synchronizedList(mutableListOf<Int?>())
        val threads = List(20) { Thread { results += runCatching { status(post(s)) }.getOrNull() }.apply { start() } }
        Thread.sleep(700)
        gate.countDown()
        threads.forEach { it.join() }
        assertEquals(1, most.get())
        assertTrue(results.count { it == 200 } < 20)
        Thread.sleep(700)
        assertEquals(200, status(post(s)))
    }

    @Test fun malformedRequestsAreRefused() {
        val s = open()
        val bad = listOf(
            "nonsense\r\n\r\n", "GET / HTTP/1.0\r\n\r\n", "GET / HTTP/1.1\r\nHost: a\r\nHost: b\r\n\r\n",
            "GET / HTTP/1.1\r\n folded: x\r\n\r\n",
        )
        assertEquals(List(bad.size) { 400 }, bad.map { status(exchange(s, it.toByteArray())) })
        assertNull(readRequest(("GET / HTTP/1.1\r\nA: " + "x".repeat(9000) + "\r\n\r\n").byteInputStream()))
        assertEquals(405, status(exchange(s, "PUT / HTTP/1.1\r\nHost: ${s.host}\r\n\r\n".toByteArray())))
    }

    @Test fun onlyTheSameNetworkIsAccepted() {
        fun ip(text: String) = InetAddress.getByAddress(text.split(".").map { it.toInt().toByte() }.toByteArray())
        assertTrue(sameNetwork(ip("192.168.1.5"), ip("192.168.1.200"), 24))
        assertFalse(sameNetwork(ip("192.168.1.5"), ip("192.168.2.5"), 24))
        assertFalse(sameNetwork(ip("192.168.1.5"), ip("8.8.8.8"), 0))
        assertFalse(sameNetwork(ip("192.168.1.5"), InetAddress.getByName("::1"), 24))
    }
}
