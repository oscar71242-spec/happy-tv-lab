package io.github.oscar71242spec.happytv

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

enum class CloseReason { DONE, TIMEOUT, TOO_MANY_ERRORS, NETWORK, LEFT, FAILED }

enum class SaveResult(val status: Int, val message: String) {
    SAVED(200, "已存到電視"),
    TOO_LARGE(413, "照片太大"),
    UNSUPPORTED(415, "電視讀不到這張照片，請改用 JPEG 格式再試"),
    ALBUM_FULL(409, "電視相簿已滿，請先刪除幾張"),
    NO_SPACE(507, "電視空間不足"),
    FAILED(500, "電視無法存檔，原有的照片沒有受影響"),
    FAILED_LEFTOVER(500, "電視無法存檔，而且有一個檔案清不掉，請重新開啟電視上的 App 檢查相簿"),
}

data class ServerLimits(
    val sessionMillis: Long = 5 * 60_000L,
    val requestMillis: Long = 90_000L,
    val readMillis: Int = 10_000,
    val maxBytes: Long = 20L * 1024 * 1024,
    val maxPhotos: Int = 20,
    val maxClients: Int = 3,
    val maxErrors: Int = 5,
    val minFreeBytes: Long = 100L * 1024 * 1024,
)

/**
 * 只在「匯入照片」畫面開啟期間存在的小型接收器。
 *
 * 只綁定一個區域 IPv4 位址，只接受同一網段；代碼一次有效且不寫入紀錄。
 * 代碼放在網址的 # 之後，瀏覽器不會把它放進請求網址，而是由頁面放在標頭送出。
 * 本類別只接收連線，不會主動連線到任何地方。
 *
 * 關閉與存檔的界線：prepare 可能很慢，只處理暫存檔；commit 很快，與關閉互斥。
 * 因此一旦關閉，就不會再有新照片進入相簿，回報的張數也不會再改變。
 */
class PhotoServer(
    private val address: Inet4Address,
    private val prefixLength: Int,
    tempRoot: File,
    private val prepare: (File, File) -> SaveResult,
    private val commit: (File) -> SaveResult,
    private val onSaved: (Int) -> Unit,
    private val onClosed: (CloseReason, Int) -> Unit,
    private val limits: ServerLimits = ServerLimits(),
    private val networkOk: () -> Boolean = { true },
) : Closeable {
    private val tempDir = File(tempRoot, "session-${randomText()}")
    private val lock = Any()
    private val token = randomText()
    private val nonce = randomText()
    private val listener = ServerSocket()
    private val clients = ConcurrentHashMap<Socket, Long>()
    private val closed = AtomicBoolean()
    private val errors = AtomicInteger()
    private var saved = 0
    private val uploading = AtomicBoolean()
    private lateinit var host: String
    @Volatile private var sessionEnd = 0L

    /** 接收埠已經失效；正在確認原因時也不可以再存照片。 */
    @Volatile private var broken = false

    /** 給 QR Code 用的完整網址；含代碼，不可寫入紀錄。 */
    val link: String get() = "http://$host/#$token"
    val isClosed: Boolean get() = closed.get()

    fun start() {
        check(tempDir.mkdirs()) { "無法建立暫存資料夾" }
        listener.soTimeout = 250
        listener.bind(InetSocketAddress(address, 0), 4)
        host = "${address.hostAddress}:${listener.localPort}"
        sessionEnd = System.nanoTime() + limits.sessionMillis * 1_000_000
        thread(name = "photo-accept", isDaemon = true) { acceptLoop() }
    }

    override fun close() = finish(CloseReason.LEFT)

    private fun finish(reason: CloseReason) {
        val total = synchronized(lock) {
            if (!closed.compareAndSet(false, true)) return
            saved
        }
        runCatching { listener.close() }
        clients.keys.forEach { runCatching { it.close() } }
        // 還在解碼的那一張會因為檔案消失或已關閉而放棄，並在結束時再清一次。
        tempDir.deleteRecursively()
        onClosed(reason, total)
    }

    private fun expired() = System.nanoTime() - sessionEnd >= 0

    private fun acceptLoop() {
        var nextCheck = System.nanoTime()
        while (!closed.get()) {
            val now = System.nanoTime()
            if (expired()) return finish(CloseReason.TIMEOUT)
            if (now - nextCheck >= 0) {
                if (!networkOk()) return finish(CloseReason.NETWORK)
                nextCheck = now + 1_000_000_000
            }
            clients.forEach { (socket, started) ->
                if (now - started > limits.requestMillis * 1_000_000) runCatching { socket.close() }
            }
            val socket = try {
                listener.accept()
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: IOException) {
                // 網路中斷時，系統可能先切斷接收埠、稍後才移除位址；先停止接收，再確認原因。
                broken = true
                runCatching { listener.close() }
                repeat(10) {
                    if (closed.get()) return
                    if (!networkOk()) return finish(CloseReason.NETWORK)
                    Thread.sleep(200)
                }
                return finish(CloseReason.FAILED)
            }
            if (!sameNetwork(address, socket.inetAddress, prefixLength) || clients.size >= limits.maxClients) {
                runCatching { socket.close() }
                continue
            }
            clients[socket] = System.nanoTime()
            if (closed.get()) {
                runCatching { socket.close() }
                return
            }
            thread(name = "photo-client", isDaemon = true) {
                try {
                    handle(socket)
                } catch (_: Exception) {
                    // 連線中斷或逾時：暫存檔在 receive() 清除，不留紀錄。
                } finally {
                    clients.remove(socket)
                    runCatching { socket.close() }
                }
            }
        }
    }

    private class Reply(
        val status: Int,
        val body: String,
        val type: String = "text/plain",
        val thenClose: CloseReason? = null,
    )

    private fun handle(socket: Socket) {
        socket.soTimeout = limits.readMillis
        val input = socket.getInputStream().buffered()
        val output = socket.getOutputStream()
        val request = readRequest(input)
        val reply = if (request == null) Reply(400, "無法處理") else route(request, input, output, clients[socket])
        try {
            output.write(render(reply))
            output.flush()
            if (reply.thenClose != null) runCatching { socket.shutdownOutput() }
        } finally {
            // 就算手機已經斷線、回覆送不出去，該關閉時仍然要關閉。
            reply.thenClose?.let(::finish)
        }
        if (reply.thenClose != null) return
        // 先送完回覆再少量讀掉剩餘內容，手機才看得到錯誤原因。
        runCatching {
            socket.shutdownOutput()
            socket.soTimeout = 500
            val buffer = ByteArray(16 * 1024)
            var left = 256 * 1024
            while (left > 0) {
                val n = input.read(buffer)
                if (n < 0) break
                left -= n
            }
        }
    }

    private fun route(request: HttpRequest, input: InputStream, output: OutputStream, started: Long?): Reply {
        if (request.headers["host"] != host) return refuse()
        if (request.method == "GET") {
            return if (request.path == "/") Reply(200, uploadPage(nonce, limits), "text/html") else Reply(404, "沒有這個頁面")
        }
        if (request.method != "POST") return Reply(405, "不支援")
        if (request.headers["origin"] != "http://$host") return refuse()
        val given = request.headers["x-happy-token"].orEmpty()
        if (!MessageDigest.isEqual(given.toByteArray(), token.toByteArray())) return refuse()
        return when (request.path) {
            "/photo" -> receive(request, input, output, started ?: return Reply(400, "無法處理"))
            "/done" -> Reply(200, "完成", thenClose = CloseReason.DONE)
            else -> Reply(404, "沒有這個頁面")
        }
    }

    private fun refuse(): Reply {
        val tooMany = errors.incrementAndGet() >= limits.maxErrors
        return Reply(403, "代碼無效，請重新掃描電視上的 QR Code",
            thenClose = if (tooMany) CloseReason.TOO_MANY_ERRORS else null)
    }

    private fun receive(request: HttpRequest, input: InputStream, output: OutputStream, started: Long): Reply {
        if ("transfer-encoding" in request.headers) return Reply(411, "缺少檔案大小")
        val length = request.headers["content-length"]?.takeIf { it.matches(Regex("[0-9]{1,12}")) }?.toLong()
            ?: return Reply(411, "缺少檔案大小")
        if (length > limits.maxBytes) return SaveResult.TOO_LARGE.reply()
        if (length == 0L) return SaveResult.UNSUPPORTED.reply()
        if (synchronized(lock) { saved } >= limits.maxPhotos) return Reply(409, "這次已達 ${limits.maxPhotos} 張上限")
        if (tempDir.usableSpace - length < limits.minFreeBytes) return SaveResult.NO_SPACE.reply()
        if (!uploading.compareAndSet(false, true)) return Reply(503, "上一張還在處理，請稍候")
        val temp = File(tempDir, "upload")
        val staged = File(tempDir, "staged")
        try {
            if (request.headers["expect"].equals("100-continue", ignoreCase = true)) {
                output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray())
                output.flush()
            }
            temp.outputStream().use { file ->
                val buffer = ByteArray(64 * 1024)
                var left = length
                while (left > 0) {
                    val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                    if (n < 0) throw IOException("連線中斷")
                    file.write(buffer, 0, n)
                    left -= n
                }
            }
            val prepared = prepare(temp, staged)
            if (prepared != SaveResult.SAVED) return prepared.reply()
            return synchronized(lock) {
                // 不等背景檢查，直接在存檔前確認：未關閉、未逾時、網路仍在。
                if (closed.get() || broken || expired() || !networkOk()) throw IOException("已關閉")
                // 關閉連線不會中止解碼，所以存檔前要再確認一次有沒有超過時限。
                if (System.nanoTime() - started > limits.requestMillis * 1_000_000) throw IOException("處理太久")
                commit(staged).also { if (it == SaveResult.SAVED) onSaved(++saved) }
            }.reply()
        } finally {
            temp.delete()
            staged.delete()
            if (closed.get()) tempDir.deleteRecursively()
            uploading.set(false)
        }
    }

    private fun SaveResult.reply() = Reply(status, message)

    private fun render(reply: Reply): ByteArray {
        val body = reply.body.toByteArray()
        val head = listOf(
            "HTTP/1.1 ${reply.status} ${if (reply.status == 200) "OK" else "Error"}",
            "Content-Type: ${reply.type}; charset=utf-8",
            "Content-Length: ${body.size}",
            "Connection: close",
            "Cache-Control: no-store",
            "Referrer-Policy: no-referrer",
            "X-Content-Type-Options: nosniff",
            "X-Frame-Options: DENY",
            // 頁面不能載入任何第三方資源，只能連回電視。
            "Content-Security-Policy: default-src 'none'; script-src 'nonce-$nonce'; " +
                "style-src 'nonce-$nonce'; connect-src 'self'; base-uri 'none'; form-action 'none'",
        ).joinToString("\r\n", postfix = "\r\n\r\n")
        return head.toByteArray() + body
    }
}

class HttpRequest(val method: String, val path: String, val headers: Map<String, String>)

/** 只接受簡單明確的 HTTP/1.1 請求；格式不明、過長或標頭重複一律拒絕。 */
fun readRequest(input: InputStream, maxBytes: Int = 8 * 1024): HttpRequest? {
    val raw = StringBuilder()
    while (!raw.endsWith("\r\n\r\n")) {
        val b = input.read()
        if (b < 0 || raw.length >= maxBytes) return null
        raw.append(b.toChar())
    }
    val lines = raw.dropLast(4).split("\r\n")
    val first = lines[0].split(" ")
    if (first.size != 3 || first[2] != "HTTP/1.1") return null
    val headers = HashMap<String, String>()
    for (line in lines.drop(1)) {
        val name = line.substringBefore(':', "").lowercase()
        if (!name.matches(Regex("[a-z0-9-]+"))) return null
        if (headers.put(name, line.substringAfter(':').trim()) != null) return null
    }
    return HttpRequest(first[0], first[1], headers)
}

private fun randomText(): String = ByteArray(16).let {
    SecureRandom().nextBytes(it)
    Base64.getUrlEncoder().withoutPadding().encodeToString(it)
}

fun sameNetwork(a: InetAddress, b: InetAddress, prefix: Int): Boolean {
    if (a !is Inet4Address || b !is Inet4Address || prefix !in 8..32) return false
    fun bits(x: InetAddress) = x.address.fold(0) { sum, byte -> (sum shl 8) or (byte.toInt() and 0xFF) }
    return (bits(a) xor bits(b)) ushr (32 - prefix) == 0 || a == b
}

/** 開始接收時使用的位址是否仍在原本的有線或 Wi-Fi 介面上。 */
fun stillOnLan(address: Inet4Address): Boolean = findLanAddresses().any { it.first == address }

/** 目前有線或 Wi-Fi 的區域 IPv4；不使用 VPN、行動網路、熱點或其他介面。 */
fun findLanAddress(): Pair<Inet4Address, Int>? = findLanAddresses().firstOrNull()

private fun findLanAddresses(): List<Pair<Inet4Address, Int>> = runCatching {
    NetworkInterface.getNetworkInterfaces().asSequence()
        .filter { it.name.matches(Regex("(eth|wlan)[0-9]")) && it.isUp && !it.isLoopback }
        .sortedBy { it.name }
        .flatMap { it.interfaceAddresses.asSequence() }
        .mapNotNull { entry ->
            (entry.address as? Inet4Address)?.takeIf { it.isSiteLocalAddress }
                ?.let { it to entry.networkPrefixLength.toInt() }
        }
        .toList()
}.getOrDefault(emptyList())

private fun uploadPage(nonce: String, limits: ServerLimits): String = """<!doctype html>
<html lang="zh-Hant"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>傳照片到幸福電視</title>
<style nonce="$nonce">
body{margin:0;padding:28px 20px;background:#0a111c;color:#f5f2ed;font:18px/1.6 -apple-system,sans-serif}
h1{font-size:26px;margin:0 0 8px}.warn{color:#ffc66d}p{color:#d6d9df;margin:8px 0}
label,button{display:block;width:100%;box-sizing:border-box;margin:20px 0;padding:18px;border:0;border-radius:14px;
background:#ffc66d;color:#0a111c;font:600 20px/1.3 inherit;font-family:inherit;text-align:center}
input{position:absolute;opacity:0;width:1px;height:1px}input:focus+label{outline:3px solid #fff}
button{background:#42362b;color:#fff5e6}li{margin:6px 0}[hidden]{display:none}
</style></head><body>
<h1>傳照片到幸福電視</h1>
<p>照片只會傳到你家的電視，不會上傳到網路。</p>
<p class="warn">傳輸沒有加密：連在同一個 Wi-Fi 的人，理論上可能攔截到照片。請只在自己家裡的 Wi-Fi 使用。</p>
<input id="pick" type="file" multiple accept="image/jpeg,image/png,image/webp">
<label id="choose" for="pick">選擇照片</label>
<p id="state" role="status">一次最多 ${limits.maxPhotos} 張，每張 ${limits.maxBytes / 1024 / 1024} MB 以內。</p>
<p>iPhone 的 HEIC 照片通常會自動轉成 JPEG；選不到或失敗時，請先另存成 JPEG。</p>
<ul id="list"></ul><button id="done" hidden>完成並關閉</button>
<script nonce="$nonce">
(function(){
var token=location.hash.slice(1);history.replaceState(null,"",location.pathname);
var pick=document.getElementById("pick"),choose=document.getElementById("choose"),
state=document.getElementById("state"),list=document.getElementById("list"),done=document.getElementById("done");
function send(path,body){return fetch(path,{method:"POST",body:body,headers:{"X-Happy-Token":token}})
.then(function(r){return r.text().then(function(t){return{ok:r.ok,text:t}})})
.catch(function(){return{ok:false,text:"連線中斷，請確認電視仍停在匯入畫面"}})}
function finish(){return send("/done","").then(function(r){
state.textContent=r.ok?"完成，電視已停止接收。可以關閉這個頁面。":r.text;
if(r.ok){choose.hidden=true;done.hidden=true}})}
done.onclick=finish;
pick.onchange=async function(){
var all=Array.from(pick.files),files=all.slice(0,${limits.maxPhotos}),bad=0;if(!all.length)return;
pick.disabled=true;choose.hidden=true;done.hidden=true;list.textContent="";
function note(t){var li=document.createElement("li");li.textContent=t;list.appendChild(li)}
if(all.length>files.length)note("你選了 "+all.length+" 張，一次最多 ${limits.maxPhotos} 張，後面 "+(all.length-files.length)+" 張不會傳。");
for(var i=0;i<files.length;i++){
state.textContent="正在傳第 "+(i+1)+" 張，共 "+files.length+" 張，請不要關閉畫面";
var r=files[i].size>${limits.maxBytes}?{ok:false,text:"照片太大"}:await send("/photo",files[i]);
note("第 "+(i+1)+" 張："+r.text);if(!r.ok)bad++}
pick.value="";pick.disabled=false;
if(bad||all.length>files.length){state.textContent=(bad?bad+" 張沒有成功。":"")+"可以再選其他照片，或直接完成。";choose.hidden=false;done.hidden=false}
else await finish()};
})();
</script></body></html>"""
