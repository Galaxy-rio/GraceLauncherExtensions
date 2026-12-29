package com.galaxyrio.gracelauncher.search.network

import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class SearchNetworkTest {
    @Test fun suggestionsUseOnlyExplicitSourcesAndEncodeTheEntireQuery() {
        val query = "安卓 & C++ #1"
        val engines = mapOf("google" to "suggestqueries.google.com", "bing" to "www.bing.com",
            "duckduckgo" to "duckduckgo.com")
        for ((engine, host) in engines) {
            val req = SearchNetwork.suggestionRequest(query, engine)!!
            assertTrue(req.url.isHttps)
            assertEquals(host, req.url.host)
            assertNull(req.header("Authorization"))
            assertEquals(query, req.url.queryParameter(if (engine == "bing") "query" else "q"))
        }
        assertNull(SearchNetwork.suggestionRequest(query, "custom"))
        assertNull(SearchNetwork.suggestionRequest(query, "qwant"))
        assertNull(SearchNetwork.suggestionRequest(" ", "google"))
    }

    @Test fun suggestionsExcludeInputDuplicatesControlsAndLongLists() {
        val json = """["Grace",["Grace","GRACE SEARCH","grace search","",null,3,"a\nb","Launcher","搜索","x","y","z"]]"""
        assertEquals(listOf("GRACE SEARCH", "Launcher", "搜索", "x", "y"), SearchNetwork.parseSuggestions("grace", json))
    }

    @Test fun ratesIncludeEuroBaseAndPublicationDate() {
        val xml = """
            <gesmes:Envelope xmlns:gesmes="urn:gesmes" xmlns="urn:ecb">
              <Cube><Cube time="2026-12-22">
                <Cube currency="USD" rate="1.12"/>
                <Cube currency="CNY" rate="7.89"/>
                <Cube currency="CNY" rate="7.80"/>
                <Cube currency="BAD" rate="NaN"/>
                <Cube currency="FOO" rate="0"/>
              </Cube></Cube>
            </gesmes:Envelope>
        """
        val rows = SearchNetwork.parseRates(xml)
        assertTrue(rows.all { it.date == "2026-12-22" })
        assertEquals(mapOf("EUR" to 1.0, "USD" to 1.12, "CNY" to 7.89), rows.associate { it.code to it.rate })
        assertThrows(IllegalArgumentException::class.java) { SearchNetwork.parseRates(xml.replace("USD", "X")) }
    }

    @Test fun externalEntitiesNeverReachTheXmlReader() {
        val xml = """<!DOCTYPE x [<!ENTITY a SYSTEM "file:///private">]><test>&a;</test>"""
        assertThrows(IllegalArgumentException::class.java) { parseXml(xml) }
    }

    private val account = CloudAccount("https://files.example.org/mycloud", "a+b", "secret", CloudType.Nextcloud)

    @Test fun davLoginOnlyProbesTheAccountHomeAndRequiresExplicitScheme() {
        val req = account.verifyRequest()
        assertEquals("PROPFIND", req.method)
        assertEquals("0", req.header("Depth"))
        assertEquals("/mycloud/remote.php/dav/files/a+b/", req.url.encodedPath)
        assertEquals("files.example.org", req.url.host)
        assertTrue(req.header("Authorization")!!.startsWith("Basic "))
        assertFalse(req.url.toString().contains("secret"))
        for (bad in listOf("files.example.org", "ftp://example.org", "http:example.org", "http:///example.org", "https://user:password@example.org", "https://example.org/?q=token")) {
            assertThrows(IllegalArgumentException::class.java) { CloudAccount(bad, "a", "secret", CloudType.Nextcloud) }
        }
    }

    @Test fun webDavKeepsTheEnteredSchemePortAndPath() {
        for (scheme in listOf("http", "https")) {
            val base = "$scheme://192.0.2.1:8800"
            for (path in listOf("", "/", "/My Files", "/My%20Files/")) {
                val account = CloudAccount(base + path, "user", "pwd", CloudType.WebDav)
                val req = account.verifyRequest()
                val suffix = if (path.length < 2) "/" else "/My%20Files/"
                assertEquals(base + suffix, req.url.toString())
                assertEquals("PROPFIND", req.method)
                assertEquals("0", req.header("Depth"))
                assertEquals("1", account.listRequest(account.home).header("Depth"))
            }
        }
    }

    @Test fun webDavStaysInsideTheChosenCollection() {
        val account = CloudAccount("http://files.example.org:8800/doc/", "user", "pwd", CloudType.WebDav)
        val links = listOf("/doc/", "../private", "/doc2/escape", "https://files.example.org:8800/doc/cross-scheme",
            "http://files.example.org/doc/wrong-port", "//elsewhere.example.org/doc/other", "child%2Ftest",
            "http://u:p@files.example.org:8800/doc/credentials", "/doc/sub/", "/doc/name%20here.pdf")
        val xml = """<d:multistatus xmlns:d="DAV:">""" + links.joinToString("") { link ->
            "<d:response><d:href>$link</d:href><d:propstat><d:prop>" +
                (if (link.endsWith('/')) "<d:resourcetype><d:collection/></d:resourcetype>" else "") +
                "</d:prop></d:propstat></d:response>"
        } + "</d:multistatus>"
        val rows = account.results(xml)
        assertEquals(listOf("sub", "name here.pdf"), rows.map { it.name })
        assertEquals("http://files.example.org:8800/doc/sub/", account.openUrl(rows.first().id))
        assertNull(account.openUrl(account.session + "//doc/../outside"))
        assertThrows(IllegalArgumentException::class.java) {
            SearchNetwork.request(okhttp3.Request.Builder().url("http://example.invalid").build(), null, 1, 8)
        }
    }

    @Test fun fileReadsAreBoundToOneAccountAndDirectoryAndKeepThePathEncoded() {
        val drive = CloudAccount("http://files.example.org:8800/doc/", "demo", "pwd", CloudType.WebDav)
        val id = drive.session + "//doc/meeting%20notes%231.txt"
        val request = drive.fileRequest(id, 10L..42L)
        assertEquals("GET", request.method)
        assertEquals("bytes=10-42", request.header("Range"))
        assertEquals("http://files.example.org:8800/doc/meeting%20notes%231.txt", request.url.toString())
        assertEquals("http://files.example.org:8800/doc/%5Bdraft%5D.pdf", drive.openUrl(drive.session + "//doc/[draft].pdf"))
        for (path in listOf("/doc/", "/doc/subdir/", "/doc/%2E%2E/private", "/doc2/file", "/doc/a%2Fb")) {
            assertThrows(IllegalArgumentException::class.java) { drive.fileRequest(drive.session + "/" + path) }
        }
        assertThrows(IllegalArgumentException::class.java) { drive.fileRequest("other//doc/file") }
        assertThrows(IllegalArgumentException::class.java) { account.fileRequest(account.session + "/123") }
    }

    @Test fun cloudSearchUsesProviderSpecificDavMethodsAndEscapesInput() {
        val query = "A]]>文档&<test>"
        val next = account.searchRequest(query)
        val own = CloudAccount("https://example.org/", "user", "pwd", CloudType.OwnCloud).searchRequest(query)
        assertEquals("SEARCH", next.method)
        assertEquals("REPORT", own.method)
        assertEquals("/mycloud/remote.php/dav/", next.url.encodedPath)
        assertEquals("/remote.php/dav/files/user/", own.url.encodedPath)
        val nextXml = parseXml(Buffer().apply { next.body!!.writeTo(this) }.readUtf8())
        val ownXml = parseXml(Buffer().apply { own.body!!.writeTo(this) }.readUtf8())
        assertEquals("%$query%", nextXml.descendants("literal").single().textContent)
        assertEquals(query, ownXml.descendants("pattern").single().textContent)
        assertEquals("/files/a+b", nextXml.descendants("href").single().textContent)
    }

    @Test fun multistatusResultsCannotRedirectCredentialsOrOpenInADifferentAccount() {
        val xml = """
            <d:multistatus xmlns:d="DAV:" xmlns:cloud="http://owncloud.org/ns">
              <d:response><d:href>/mycloud/remote.php/dav/files/a%2Bb/Folder%20A/hello%20world.pdf</d:href>
                <d:propstat><d:prop><cloud:fileid>13</cloud:fileid><cloud:size>123</cloud:size>
                  <d:getcontenttype>application/pdf</d:getcontenttype>
                  <d:getlastmodified>Tue, 15 Nov 1994 08:12:31 GMT</d:getlastmodified>
                </d:prop></d:propstat>
              </d:response>
              <d:response><d:href>https://other.example.org/files/u/Photos/</d:href>
                <d:propstat><d:prop><cloud:fileid>14</cloud:fileid><d:displayname>Photos</d:displayname>
                  <d:resourcetype><d:collection/></d:resourcetype>
                </d:prop></d:propstat>
              </d:response>
              <d:response><cloud:fileid>../../</cloud:fileid><d:displayname>No</d:displayname></d:response>
            </d:multistatus>
        """
        val results = account.results(xml)
        assertEquals(2, results.size)
        val (file, dir) = results
        assertEquals("hello world.pdf", file.name)
        assertEquals("/Folder A", file.folder)
        assertEquals(123L, file.size)
        assertTrue(file.modified > 0)
        assertEquals("application/pdf", file.mime)
        assertTrue(dir.directory)
        assertEquals("https://files.example.org/mycloud/f/14", account.openUrl(dir.id))
        assertNull(account.openUrl(account.session + "/../"))
        val newAccount = CloudAccount("https://files.example.org", "bob", "secret", CloudType.Nextcloud)
        assertNull(newAccount.openUrl(file.id))
    }
}
