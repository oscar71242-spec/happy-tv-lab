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
    }) = PhotoServer(local, 8, dir, { from, to -> save(from).also { from.copyTo(to) } }, { SaveResult.SAVED },
        {}, { r, _ -> reason.set(r) }, limits).also { it.start(); server = it }

    private fun uploads() = dir.walk().filter { it.isFile }.toList()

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

    private fun assertReason(expected: CloseReason) {
        repeat(40) { if (reason.get() == null) Thread.sleep(50) }
        assertEquals(expected, reason.get())
    }

    private fun waitNoTemp() {
        repeat(60) { if (uploads().isNotEmpty()) Thread.sleep(50) }
        assertEquals(emptyList<File>(), uploads())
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
        val other = PhotoServer(local, 8, dir, { _, _ -> SaveResult.SAVED }, { SaveResult.SAVED }, {}, { _, _ -> }, small).also { it.start() }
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
        assertReason(CloseReason.TOO_MANY_ERRORS)
    }

    @Test fun doneRevokesTheCodeAndClosesThePort() {
        val s = open()
        post(s)
        assertEquals(200, status(post(s, "/done", ByteArray(0))))
        waitClosed(s)
        assertReason(CloseReason.DONE)
    }

    @Test fun leavingClosesThePortAndActiveUpload() {
        val s = open()
        val socket = Socket(local, s.port)
        socket.getOutputStream().write(
            "POST /photo HTTP/1.1\r\nHost: ${s.host}\r\nOrigin: http://${s.host}\r\nX-Happy-Token: ${s.token}\r\nContent-Length: 900\r\n\r\nabc".toByteArray(),
        )
        repeat(60) { if (uploads().isEmpty()) Thread.sleep(50) }
        assertEquals(1, uploads().size)
        s.close()
        waitClosed(s)
        waitNoTemp()
        assertTrue(received.isEmpty())
        socket.close()
    }

    /** 存檔分成兩步，可以在任一步停住，用來測關閉與存檔同時發生。 */
    private inner class Slow(limits: ServerLimits = small, networkOk: () -> Boolean = { true }) {
        val preparing = CountDownLatch(1)
        val letPrepare = CountDownLatch(1)
        val committing = CountDownLatch(1)
        val letCommit = CountDownLatch(1)
        val commits = AtomicInteger()
        val total = AtomicInteger(-1)
        val s = PhotoServer(local, 8, dir, { from, to ->
            preparing.countDown(); letPrepare.await(5, TimeUnit.SECONDS)
            from.copyTo(to); SaveResult.SAVED
        }, {
            committing.countDown(); letCommit.await(5, TimeUnit.SECONDS)
            commits.incrementAndGet(); SaveResult.SAVED
        }, {}, { r, n -> total.set(n); reason.set(r) }, limits, networkOk).also { it.start(); server = it }
        val reply = AtomicReference("")
        val upload = Thread { reply.set(runCatching { post(s) }.getOrDefault("")) }.apply { start() }

        fun assertNothingSaved(why: CloseReason) {
            waitClosed(s)
            assertReason(why)
            assertEquals(0, total.get())
            letPrepare.countDown()
            upload.join(5000)
            Thread.sleep(200)
            assertEquals(0, commits.get())
            assertReason(why)
            assertFalse(status(reply.get()) == 200)
            waitNoTemp()
            repeat(40) { if (dir.list()!!.isNotEmpty()) Thread.sleep(50) }
            assertEquals("本輪暫存資料夾要清除", 0, dir.list()!!.size)
        }
    }

    @Test fun leavingWhileDecodingSavesNothing() {
        val t = Slow()
        assertTrue(t.preparing.await(5, TimeUnit.SECONDS))
        t.s.close()
        t.assertNothingSaved(CloseReason.LEFT)
    }

    @Test fun timeoutWhileDecodingSavesNothing() {
        val t = Slow(small.copy(sessionMillis = 600))
        assertTrue(t.preparing.await(5, TimeUnit.SECONDS))
        t.assertNothingSaved(CloseReason.TIMEOUT)
    }

    @Test fun doneFromAnotherConnectionWhileDecodingSavesNothing() {
        val t = Slow()
        assertTrue(t.preparing.await(5, TimeUnit.SECONDS))
        assertEquals(200, status(post(t.s, "/done", ByteArray(0))))
        t.assertNothingSaved(CloseReason.DONE)
    }

    @Test fun closingWaitsForACommitAndCountsIt() {
        val t = Slow()
        t.letPrepare.countDown()
        assertTrue(t.committing.await(5, TimeUnit.SECONDS))
        val closing = Thread { t.s.close() }.apply { start() }
        Thread.sleep(200)
        assertFalse("存檔最後一步還沒完成，不可以先回報關閉", t.s.isClosed)
        t.letCommit.countDown()
        closing.join(5000)
        assertEquals(1, t.commits.get())
        assertEquals(1, t.total.get())
    }

    /** 手機送出完成後立刻強制斷線，回覆送不出去，仍然要關閉。 */
    @Test fun doneClosesEvenWhenTheReplyCannotBeSent() {
        repeat(20) {
            reason.set(null)
            val s = open()
            Socket(local, s.port).use {
                it.setSoLinger(true, 0)
                it.getOutputStream().write(
                    "POST /done HTTP/1.1\r\nHost: ${s.host}\r\nOrigin: http://${s.host}\r\nX-Happy-Token: ${s.token}\r\nContent-Length: 0\r\n\r\n".toByteArray(),
                )
                Thread.sleep(it.localPort % 3L)
            }
            // 重設連線可能在伺服器讀到之前就到達；那種情況代表沒有收到「完成」，不算數。
            repeat(20) { if (!s.isClosed) Thread.sleep(20) }
            if (s.isClosed) assertReason(CloseReason.DONE) else s.close()
        }
    }

    /** 背景檢查還沒發現斷網之前，存檔前的檢查就要擋下。 */
    @Test fun networkLossIsCheckedRightBeforeSaving() {
        val ok = java.util.concurrent.atomic.AtomicBoolean(true)
        repeat(5) {
            ok.set(true)
            reason.set(null)
            val t = Slow(networkOk = ok::get)
            assertTrue(t.preparing.await(5, TimeUnit.SECONDS))
            ok.set(false)
            t.letPrepare.countDown()
            t.letCommit.countDown()
            t.upload.join(5000)
            assertEquals(0, t.commits.get())
            waitClosed(t.s)
            assertReason(CloseReason.NETWORK)
        }
    }

    /** 接收埠突然失效、正在確認原因的期間，不可以再存照片。 */
    @Test fun brokenListenerStopsSavingImmediately() {
        val t = Slow()
        assertTrue(t.preparing.await(5, TimeUnit.SECONDS))
        val field = PhotoServer::class.java.getDeclaredField("listener").apply { isAccessible = true }
        (field.get(t.s) as java.net.ServerSocket).close()
        Thread.sleep(300)
        assertFalse("仍在確認原因", t.s.isClosed)
        t.letPrepare.countDown()
        t.letCommit.countDown()
        t.upload.join(5000)
        assertEquals(0, t.commits.get())
        waitClosed(t.s)
        assertReason(CloseReason.FAILED)
        assertEquals(0, t.total.get())
    }

    @Test fun requestThatTookTooLongIsNotSaved() {
        val t = Slow(small.copy(requestMillis = 300))
        assertTrue(t.preparing.await(5, TimeUnit.SECONDS))
        Thread.sleep(800)
        t.letPrepare.countDown()
        t.letCommit.countDown()
        t.upload.join(5000)
        Thread.sleep(200)
        assertEquals(0, t.commits.get())
        assertFalse(t.s.isClosed)
        waitNoTemp()
    }

    @Test fun reopeningImmediatelyIsNotAffectedByTheOldSession() {
        val old = Slow()
        assertTrue(old.preparing.await(5, TimeUnit.SECONDS))
        old.s.close()
        val fresh = open()
        assertEquals(200, status(post(fresh)))
        old.letPrepare.countDown()
        old.upload.join(5000)
        assertEquals(200, status(post(fresh)))
        assertEquals(0, old.commits.get())
        assertEquals(2, received.size)
        assertFalse(fresh.isClosed)
    }

    @Test fun losingTheNetworkClosesTheServer() {
        val ok = AtomicReference(true)
        val s = PhotoServer(local, 8, dir, { _, _ -> SaveResult.SAVED }, { SaveResult.SAVED }, {},
            { r, _ -> reason.set(r) }, small, networkOk = { ok.get() }).also { it.start(); server = it }
        Thread.sleep(1200)
        assertFalse(s.isClosed)
        ok.set(false)
        waitClosed(s)
        assertReason(CloseReason.NETWORK)
    }

    /** 用不同的來源位址實際連線：同網段可以，不同網段一連上就被切斷。 */
    @Test fun otherNetworksAreDisconnected() {
        val s = PhotoServer(local, 24, dir, { _, _ -> SaveResult.SAVED }, { SaveResult.SAVED }, {}, { _, _ -> }, small)
            .also { it.start(); server = it }
        fun from(last: ByteArray) = Socket(local, s.port, InetAddress.getByAddress(last), 0).use {
            it.soTimeout = 3000
            runCatching {
                it.getOutputStream().write("GET / HTTP/1.1\r\nHost: ${s.host}\r\n\r\n".toByteArray())
                it.getInputStream().readBytes().decodeToString()
            }.getOrDefault("")
        }
        assertEquals(200, status(from(byteArrayOf(127, 0, 0, 9))))
        assertEquals("", from(byteArrayOf(127, 0, 1, 9)))
    }

    @Test fun sessionTimesOut() {
        val s = open(small.copy(sessionMillis = 400))
        waitClosed(s)
        assertReason(CloseReason.TIMEOUT)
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
        // 上一張剛收尾時可能短暫回覆「請稍候」。
        val next = generateSequence { status(post(s)).also { if (it == 503) Thread.sleep(50) } }.take(20).first { it != 503 }
        assertEquals(200, next)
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
        assertEquals(dir.canonicalFile, names.single().canonicalFile.parentFile.parentFile)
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
