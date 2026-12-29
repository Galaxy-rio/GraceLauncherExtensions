package com.galaxyrio.gracelauncher.search

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import com.galaxyrio.gracelauncher.search.network.CloudAccount
import com.galaxyrio.gracelauncher.search.network.CloudType
import org.junit.Assert.*
import org.junit.Test

class CloudClientsTest {
    private val link = "https://files.example.org:9443/team/f/42"

    private class ClientContext(val installed: String? = null) :
        ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
        val attempts = mutableListOf<Intent>()

        override fun startActivity(intent: Intent) {
            attempts.add(intent)
            if (intent.`package` == installed) return
            if (intent.`package` == "com.nextcloud.client") throw SecurityException()
            throw ActivityNotFoundException()
        }
    }

    @Test fun nextcloudPrefersReleaseAndStopsAsSoonAsOneClientHandlesTheLink() {
        val release = ClientContext("com.nextcloud.client")
        openCloudClient(release, CloudType.Nextcloud, link)
        val first = release.attempts.single()
        assertEquals(Intent.ACTION_VIEW, first.action)
        assertEquals("com.nextcloud.client", first.`package`)
        assertEquals(link, first.dataString)
        assertNull(first.extras)

        val beta = ClientContext("com.nextcloud.android.beta")
        openCloudClient(beta, CloudType.Nextcloud, link)
        assertEquals(listOf("com.nextcloud.client", "com.nextcloud.android.beta"), beta.attempts.map { it.`package` })
    }

    @Test fun ownCloudOnlySendsTheCustomSchemeToItsClient() {
        val context = ClientContext("com.owncloud.android")
        openCloudClient(context, CloudType.OwnCloud, link)
        val app = context.attempts.single()
        assertEquals("com.owncloud.android", app.`package`)
        assertEquals("owncloud://files.example.org:9443/team/f/42", app.dataString)
        assertNull(app.extras)
    }

    @Test fun missingClientsFallBackToOriginalWebLinkWithoutPassingCredentials() {
        for (type in listOf(CloudType.Nextcloud, CloudType.OwnCloud)) {
            val context = ClientContext()
            val web = "http://files.example.org:8080/cloud/f/9"
            openCloudClient(context, type, web)
            val fallback = context.attempts.single { it.`package` == null }
            assertEquals(web, fallback.dataString)
            assertEquals(Intent.ACTION_VIEW, fallback.action)
            assertTrue(fallback.hasCategory(Intent.CATEGORY_BROWSABLE))
            assertNull(fallback.extras)
        }
    }

    @Test fun ownCloudCompositeIdSurvivesFromSearchResultToDeepLink() {
        val id = "storage-1\$space-2!file-3"
        val xml = """<d:multistatus xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">
            <d:response><d:displayname>Report</d:displayname><oc:fileid>$id</oc:fileid></d:response>
        </d:multistatus>"""
        fun account(type: CloudType) = CloudAccount("https://files.example.org/", "user", "secret", type)
        val own = account(CloudType.OwnCloud)
        val web = checkNotNull(own.openUrl(own.results(xml).single().id))
        assertEquals("https://files.example.org/f/$id", web)
        val context = ClientContext("com.owncloud.android")
        openCloudClient(context, own.type, web)
        assertEquals("owncloud://files.example.org/f/$id", context.attempts.single().dataString)
        assertTrue(account(CloudType.Nextcloud).results(xml).isEmpty())
    }

    @Test fun refusesCredentialsAndUnexpectedPathsBeforeLaunchingAnyIntent() {
        val context = ClientContext()
        for (url in listOf("https://u:p@files.example.org/f/42", "$link?token=secret", "$link#token",
                "https://files.example.org/remote.php/dav/files/42", "https://files.example.org/f/a%2Fb")) {
            assertThrows(IllegalArgumentException::class.java) { openCloudClient(context, CloudType.OwnCloud, url) }
        }
        assertTrue(context.attempts.isEmpty())
    }
}
