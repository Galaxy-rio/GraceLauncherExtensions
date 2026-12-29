package com.galaxyrio.gracelauncher.search.network

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator

class CloudAccountsTest {
    // Use an ephemeral test key. These tests never touch device preferences or the Android keystore.
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private val root = "https://files.example.org/dav"
    private val first = CloudAccount(root, "alice", "first-password", CloudType.WebDav)
    private val second = CloudAccount(root, "bob", "second-password", CloudType.WebDav)

    private fun roundTrip(accounts: List<CloudAccount>) =
        CloudAccounts.decrypt(key, CloudAccounts.encrypt(key, accounts))

    @Test fun legacyRecordsRetainCredentialsAndSessionsWhenAddingAnotherAccount() {
        for (type in CloudType.entries) {
            val data = JSONObject().put("server", root).put("user", "legacy")
                .put("password", "old-password").put("session", "original")
            if (type == CloudType.WebDav) data.put("type", type.name)
            else data.put("owncloud", type == CloudType.OwnCloud)
            val encoded = Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.ENCRYPT_MODE, key)
                Base64.getEncoder().encodeToString(iv + doFinal(data.toString().toByteArray()))
            }
            val old = CloudAccounts.decrypt(key, encoded)
            val saved = roundTrip(CloudAccounts.withAccount(old, second, replacing = null))
            assertEquals(listOf("original", second.session), saved.map { it.session })
            assertEquals(type, saved.first().type)
            assertEquals(root, saved.first().server.toString())
            assertEquals("legacy", saved.first().username)
            assertEquals(listOf("old-password", "second-password"), saved.map { it.password })
        }
    }

    @Test fun uniquenessUsesProviderAndNormalizedServerAndUser() {
        val duplicate = CloudAccount("https://FILES.example.org:443/dav/", "alice", "new", CloudType.WebDav)
        assertThrows(DuplicateCloudAccountException::class.java) {
            CloudAccounts.withAccount(listOf(first), duplicate, replacing = null)
        }
        val accounts = listOf(first, second,
            CloudAccount(root, "alice", "secret", CloudType.Nextcloud),
            CloudAccount("$root/other/", "alice", "secret", CloudType.WebDav),
            CloudAccount("https://files.example.org:8443/dav/", "alice", "secret", CloudType.WebDav))
        val saved = accounts.fold(emptyList<CloudAccount>()) { list, account ->
            CloudAccounts.withAccount(list, account, replacing = null)
        }
        assertEquals(accounts.map { it.session }, roundTrip(saved).map { it.session })
        assertThrows(DuplicateCloudAccountException::class.java) {
            CloudAccounts.withAccount(saved, duplicate, replacing = second.session)
        }
    }

    @Test fun editsReplaceOneSessionAndRemovingOneLeavesTheOtherUsable() {
        val original = listOf(first, second)
        val replacement = CloudAccount(root, "alice", "changed", CloudType.WebDav)
        val edited = roundTrip(CloudAccounts.withAccount(original, replacement, replacing = first.session))
        assertEquals(listOf(replacement.session, second.session), edited.map { it.session })
        assertEquals(listOf("changed", "second-password"), edited.map { it.password })
        assertThrows(IllegalArgumentException::class.java) {
            CloudAccounts.withAccount(edited, first, replacing = first.session)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CloudAccounts.withoutAccount(edited, first.session)
        }
        val remaining = roundTrip(CloudAccounts.withoutAccount(edited, replacement.session))
        assertEquals(second.session, remaining.single().session)
        assertEquals(second.password, remaining.single().password)
        assertTrue(CloudAccounts.withoutAccount(remaining, second.session).isEmpty())
    }
}
