package com.galaxyrio.gracelauncher.search

import com.galaxyrio.gracelauncher.search.network.CloudAccount
import com.galaxyrio.gracelauncher.search.network.CloudType
import com.galaxyrio.gracelauncher.search.network.SearchNetwork
import com.galaxyrio.gracelauncher.search.network.parseXml
import okhttp3.Credentials
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class WebDavHttpTest {
    private val root = "/dav/"
    private val folder = "${root}Meeting%20notes/"
    private val path = "${folder}%E5%90%88%E5%90%8C%20%231.txt"

    @Test fun plainHttpLoginAndNestedSearchStayOnTheConfiguredServer() {
        ServerSocket(0, 3, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5000
            val origin = "http://127.0.0.1:${server.localPort}"
            // Never send even these synthetic credentials through a device proxy.
            assumeTrue(ProxySelector.getDefault()?.select(URI(origin)).orEmpty().all { it.type() == Proxy.Type.DIRECT })
            val account = CloudAccount(origin + root, "demo", "test-only", CloudType.WebDav)
            val responses = FutureTask {
                val home = davResource(root)
                val child = davResource(folder)
                respondDav(server, root, 0, home)
                respondDav(server, root, 1, home + child)
                respondDav(server, folder, 1, child + davResource(path, "合同 #1.txt") + davResource(folder + "other.txt", "other.txt"))
            }
            thread(isDaemon = true, name = "TestWebDAV") { responses.run() }

            val login = SearchNetwork.request(account.verifyRequest(), null, 5, 65536L)
            assertEquals("multistatus", parseXml(login).localName)
            val matches = SearchNetwork.webDav(account, "合同", null)
            responses.get(5, TimeUnit.SECONDS)
            val file = matches.single()
            assertEquals("合同 #1.txt", file.name)
            assertFalse(file.directory)
            assertEquals(19L, file.size)
            assertEquals(origin + path, account.openUrl(file.id))
        }
    }
}

internal fun davResource(href: String, file: String? = null): String {
    val properties = if (file == null) "<d:resourcetype><d:collection/></d:resourcetype>" else """
        <d:resourcetype/><d:displayname>$file</d:displayname>
        <d:getcontenttype>text/plain</d:getcontenttype><d:getcontentlength>19</d:getcontentlength>
    """
    return """
        <d:response><d:href>$href</d:href><d:propstat>
          <d:prop>$properties</d:prop><d:status>HTTP/1.1 200 OK</d:status>
        </d:propstat></d:response>
    """
}

internal fun respondDav(server: ServerSocket, expectedPath: String, depth: Int, resources: String) {
    server.accept().use { connection ->
        connection.soTimeout = 3000
        // ISO-8859-1 keeps the reader's character count equal to Content-Length in bytes.
        val input = connection.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        assertEquals("PROPFIND $expectedPath HTTP/1.1", input.readLine())
        val headers = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }
            .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        assertEquals(depth.toString(), headers["depth"])
        assertEquals(Credentials.basic("demo", "test-only"), headers["authorization"])
        repeat(headers.getValue("content-length").toInt()) { check(input.read() != -1) }
        val body = """<d:multistatus xmlns:d="DAV:">$resources</d:multistatus>""".toByteArray()
        val response = "HTTP/1.1 207 Multi-Status\r\nContent-Type: application/xml; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        connection.getOutputStream().write(response.toByteArray() + body)
    }
}
