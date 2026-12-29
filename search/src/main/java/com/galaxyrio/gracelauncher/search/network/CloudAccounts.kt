package com.galaxyrio.gracelauncher.search.network

import android.annotation.SuppressLint
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class DuplicateCloudAccountException : IllegalArgumentException()

/** The list and all credentials share one authenticated, device-bound record. */
internal object CloudAccounts {
    private const val STORE = "AndroidKeyStore"
    private const val ALIAS = "grace.search.cloud"
    private const val CIPHER = "AES/GCM/NoPadding"
    private const val RECORD = "account"

    private fun prefs(context: Context) = context.getSharedPreferences("cloud", Context.MODE_PRIVATE)

    private fun keyStore() = KeyStore.getInstance(STORE).apply { load(null) }

    fun exists(context: Context): Boolean = prefs(context).contains(RECORD)

    @Synchronized
    fun readAll(context: Context): List<CloudAccount> {
        val encoded = prefs(context).getString(RECORD, null) ?: return emptyList()
        return decrypt(existingKey(), encoded)
    }

    @Synchronized
    fun save(context: Context, account: CloudAccount, replacing: String? = null) {
        update(context) { accounts -> withAccount(accounts, account, replacing) }
    }

    @Synchronized
    fun remove(context: Context, session: String) {
        update(context) { accounts -> withoutAccount(accounts, session) }
    }

    internal fun withoutAccount(accounts: List<CloudAccount>, session: String): List<CloudAccount> {
        val others = accounts.filterNot { it.session == session }
        require(others.size == accounts.size - 1)
        return others
    }

    internal fun withAccount(
        accounts: List<CloudAccount>, account: CloudAccount, replacing: String?,
    ): List<CloudAccount> {
        val index = accounts.indexOfFirst { it.session == replacing }
        require(replacing == null || index >= 0)
        val server = account.server.toString().trimEnd('/')
        if (accounts.any { it.session != replacing && it.type == account.type &&
                it.username == account.username && it.server.toString().trimEnd('/') == server }) {
            throw DuplicateCloudAccountException()
        }
        require(accounts.none { it.session == account.session && it.session != replacing })
        return if (index < 0) accounts + account else accounts.toMutableList().apply { set(index, account) }
    }

    private fun existingKey() = checkNotNull(keyStore().getKey(ALIAS, null) as? SecretKey)

    private fun newKey() = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).run {
        init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build())
        generateKey()
    }

    @SuppressLint("UseKtx") // Check the actual commit result before reporting success or removing the key.
    private fun update(context: Context, change: (List<CloudAccount>) -> List<CloudAccount>) {
        val prefs = prefs(context)
        val previous = prefs.getString(RECORD, null)
        // A missing key or unreadable record must never look like a new installation.
        val key = if (previous != null) existingKey() else null
        val accounts = change(if (key == null) emptyList() else decrypt(key, checkNotNull(previous)))
        val encoded = if (accounts.isEmpty()) null else encrypt(key ?: newKey(), accounts)
        if (!prefs.edit().putString(RECORD, encoded).commit()) {
            // SharedPreferences changes the in-memory value even when the disk write fails.
            prefs.edit().putString(RECORD, previous).apply()
            error("Unable to save cloud accounts")
        }
        if (accounts.isEmpty()) runCatching { keyStore().deleteEntry(ALIAS) }
    }

    internal fun encrypt(key: SecretKey, accounts: List<CloudAccount>): String {
        val rows = JSONArray()
        for (account in accounts) {
            rows.put(JSONObject()
                .put("server", account.server.toString())
                .put("user", account.username)
                .put("password", account.password)
                .put("type", account.type.name)
                .put("session", account.session))
        }
        val data = JSONObject().put("accounts", rows).toString().toByteArray()
        val sealed = Cipher.getInstance(CIPHER).run {
            init(Cipher.ENCRYPT_MODE, key)
            iv + doFinal(data)
        }
        return Base64.getEncoder().encodeToString(sealed)
    }

    internal fun decrypt(key: SecretKey, encoded: String): List<CloudAccount> {
        val sealed = Base64.getDecoder().decode(encoded)
        val record = Cipher.getInstance(CIPHER).run {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, 12))
            JSONObject(doFinal(sealed, 12, sealed.size - 12).decodeToString())
        }
        // Both earlier versions stored just one account. Upgrade only on the next successful edit.
        val rows = if (record.has("accounts")) record.getJSONArray("accounts") else JSONArray().put(record)
        return List(rows.length()) { index ->
            val data = rows.getJSONObject(index)
            val type = if (data.has("type")) CloudType.valueOf(data.getString("type"))
                else if (data.getBoolean("owncloud")) CloudType.OwnCloud else CloudType.Nextcloud
            CloudAccount(data.getString("server"), data.getString("user"), data.getString("password"),
                type, data.getString("session"))
        }
    }
}
