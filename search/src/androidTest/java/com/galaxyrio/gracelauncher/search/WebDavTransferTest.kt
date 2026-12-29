package com.galaxyrio.gracelauncher.search

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import android.system.Os
import androidx.test.platform.app.InstrumentationRegistry
import com.galaxyrio.gracelauncher.search.network.CloudAccount
import com.galaxyrio.gracelauncher.search.network.CloudAccounts
import com.galaxyrio.gracelauncher.search.network.CloudType
import kotlinx.coroutines.runBlocking
import okhttp3.Credentials
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.FileNotFoundException
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class WebDavTransferTest {
    private val app: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver get() = app.contentResolver
    private val path = "/dav/one/report%20A.pdf"
    private val block = 512 * 1024

    private fun withServer(serve: (ServerSocket) -> Unit, run: (CloudAccount) -> Unit) {
        assumeTrue(!CloudAccounts.exists(app))
        val initial = app.hasNetworkAccess()
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 8000
            val origin = "http://127.0.0.1:${server.localPort}"
            assumeTrue(ProxySelector.getDefault()?.select(URI(origin)).orEmpty().all { it.type() == Proxy.Type.DIRECT })
            val account = CloudAccount("$origin/dav/", "demo", "test-only", CloudType.WebDav)
            val result = FutureTask { serve(server) }
            thread(isDaemon = true, name = "TestWebDavTransfer") { result.run() }
            try {
                CloudAccounts.save(app, account)
                app.setNetworkAccess(true)
                run(account)
                result.get(10, TimeUnit.SECONDS)
            } finally {
                DavShares.revoke(account.session)
                CloudAccounts.remove(app, account.session)
                app.setNetworkAccess(initial)
            }
        }
    }

    private fun ServerSocket.send(
        status: String, body: ByteArray, headers: String = "", verify: (Map<String, String>) -> Unit = {},
    ) {
        accept().use { socket ->
            socket.soTimeout = 5000
            val stream = socket.getInputStream().bufferedReader()
            assertEquals("GET $path HTTP/1.1", stream.readLine())
            val request = generateSequence { stream.readLine() }.takeWhile { it.isNotEmpty() }
                .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
            assertEquals(Credentials.basic("demo", "test-only"), request["authorization"])
            assertEquals("identity", request["accept-encoding"])
            verify(request)
            val header = "HTTP/1.1 $status\r\nContent-Length: ${body.size}\r\n" +
                "Content-Type: application/octet-stream\r\n${headers}Connection: close\r\n\r\n"
            socket.getOutputStream().apply { write(header.toByteArray()); write(body); flush() }
        }
    }

    private fun share(account: CloudAccount): Uri {
        val target = OpenTarget.Cloud("${account.session}/$path", "report A.pdf")
        val data = prepareDavTransfer(app, account, target, CancellationSignal())
        return DavShares.issue(app, account.session, data)
    }

    @Test fun folderAndOrdinaryGetAreAccountScopedAndGrantOnlyOneReadOnlyFile() {
        val bytes = "private contents".toByteArray()
        withServer({ server ->
            respondDav(server, "/dav/one/", 1, davResource("/dav/one/") + davResource(path, "report A.pdf"))
            server.send("200 OK", bytes)
        }) { account ->
            val folder = "${account.session}//dav/one/"
            val file = runBlocking { loadDavFolder(app, folder) }.single()
            assertEquals("${account.session}/$path", file.id)
            val uri = share(account)
            assertEquals("content", uri.scheme)
            assertFalse(uri.toString().contains("127.0.0.1"))
            assertFalse(uri.toString().contains("demo"))
            assertEquals("application/pdf", resolver.getType(uri))
            resolver.query(uri, null, null, null, null)!!.use {
                assertTrue(it.moveToFirst())
                assertEquals("report A.pdf", it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
                assertEquals(bytes.size.toLong(), it.getLong(it.getColumnIndexOrThrow(OpenableColumns.SIZE)))
            }
            assertArrayEquals(bytes, resolver.openInputStream(uri)!!.use { it.readBytes() })
            assertThrows(FileNotFoundException::class.java) { resolver.openFileDescriptor(uri, "rw") }
            assertThrows(FileNotFoundException::class.java) { resolver.openInputStream(Uri.withAppendedPath(uri, "x")) }
            SearchRequests.cloudChanged(app, account.session)
            assertThrows(FileNotFoundException::class.java) { resolver.openInputStream(uri) }
        }
    }

    @Test fun supportsRandomAccessAndRevokingNetworkStopsFutureOpens() {
        val total = block + 32
        withServer({ server ->
            server.send("206 Partial Content", ByteArray(block) { 9 },
                "Content-Range: bytes 0-${block - 1}/$total\r\nETag: \"one\"\r\n") {
                assertEquals("bytes=0-${block - 1}", it["range"])
            }
            server.send("206 Partial Content", ByteArray(32) { 6 },
                "Content-Range: bytes $block-${total - 1}/$total\r\n") {
                assertEquals("bytes=$block-${total - 1}", it["range"])
                assertEquals("\"one\"", it["if-match"])
            }
        }) { account ->
            val uri = share(account)
            resolver.openFileDescriptor(uri, "r")!!.use { pfd ->
                assertEquals(total.toLong(), pfd.statSize)
                val out = ByteArray(8)
                assertEquals(8, Os.pread(pfd.fileDescriptor, out, 0, 8, 0L))
                assertArrayEquals(ByteArray(8) { 9 }, out)
                assertEquals(8, Os.pread(pfd.fileDescriptor, out, 0, 8, block.toLong()))
                assertArrayEquals(ByteArray(8) { 6 }, out)
            }
            app.setNetworkAccess(false)
            assertThrows(FileNotFoundException::class.java) { resolver.openInputStream(uri) }
        }
    }

    @Test fun refusesRedirectsAndInvalidRanges() {
        withServer({ server ->
            server.send("302 Found", byteArrayOf(), "Location: /outside\r\n")
            server.send("206 Partial Content", ByteArray(8), "Content-Range: bytes 2-9/10\r\n")
        }) { account ->
            assertThrows(java.io.IOException::class.java) { share(account) }
            assertThrows(IllegalArgumentException::class.java) { share(account) }
        }
    }
}
