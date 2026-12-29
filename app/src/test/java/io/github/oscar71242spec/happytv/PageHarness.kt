package io.github.oscar71242spec.happytv

import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.nio.file.Files

/** 給 scripts/page_test.py 用：啟動真正的 PhotoServer，讓真的瀏覽器操作手機頁面。 */
object PageHarness {
    @JvmStatic fun main(args: Array<String>) {
        val address = InetAddress.getByName(args[0]) as Inet4Address
        val dir = Files.createTempDirectory("page").toFile()
        lateinit var server: PhotoServer
        server = PhotoServer(address, 24, dir, { from: File, to: File ->
            when {
                from.readBytes().decodeToString(0, 4) == "FAKE" -> SaveResult.UNSUPPORTED
                else -> { from.copyTo(to); SaveResult.SAVED }
            }
        }, { SaveResult.SAVED }, { println("saved $it") }, { reason, n -> println("closed $reason $n") })
        server.start()
        println("link ${server.link}")
        while (!server.isClosed) Thread.sleep(50)
        dir.deleteRecursively()
        Thread.sleep(300)
    }
}
