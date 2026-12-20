package app.tiviate.data.account

import android.util.Base64
import android.util.Log
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Encrypts the device token at rest. The real one uses the Android Keystore; tests use a plain fake. */
interface TokenCipher {
    fun encrypt(plain: ByteArray): ByteArray
    /** Null when [blob] can't be read (the key is gone, the file was damaged or came from another device). */
    fun decrypt(blob: ByteArray): ByteArray?
}

/** AES-GCM with a key that never leaves the Android Keystore; each blob is the random IV followed by the ciphertext. */
class KeystoreCipher(private val alias: String = "sedate_account_token") : TokenCipher {
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            android.security.keystore.KeyGenParameterSpec.Builder(alias, android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    override fun encrypt(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, key()) // the Keystore picks a fresh IV
        return c.iv + c.doFinal(plain)
    }

    override fun decrypt(blob: ByteArray): ByteArray? = runCatching {
        if (blob.size <= IV_BYTES) return null
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 0, IV_BYTES))
        c.doFinal(blob, IV_BYTES, blob.size - IV_BYTES)
    }.getOrNull()

    private companion object {
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}

/**
 * This TV's sign-in on an account server. One small file of its own (not the settings DataStore, so it can never land
 * in a backup or a sync): the account's details and the device token encrypted by [cipher]. The server address typed
 * on this TV is kept in the same file and survives a sign-out. [file] belongs in the app's no-backup folder.
 */
class AccountStore(private val file: File, private val cipher: TokenCipher) : AccountSession {
    private val lock = Mutex()
    private var tokenBlob: String? = null
    @Volatile private var wipe: (suspend () -> Unit)? = null

    private val _info = MutableStateFlow<AccountInfo?>(null)
    override val info: StateFlow<AccountInfo?> = _info

    private val _server = MutableStateFlow<String?>(null)
    /** The server address saved on this TV (per device, never synced), or null. */
    val savedServer: StateFlow<String?> = _server

    init { load() }

    private fun load() {
        val json = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return
        _server.value = json.optString("server").takeIf { it.isNotEmpty() }
        val a = json.optJSONObject("account") ?: return
        tokenBlob = json.optString("token").takeIf { it.isNotEmpty() }
        if (tokenBlob == null) return
        _info.value = AccountInfo(a.optString("serverUrl"), a.optString("id"), a.optString("email"), a.optString("name"), a.optString("deviceId"))
    }

    private fun save() {
        val json = JSONObject()
        _server.value?.let { json.put("server", it) }
        val i = _info.value
        val t = tokenBlob
        if (i != null && t != null) {
            json.put("account", JSONObject().put("serverUrl", i.serverUrl).put("id", i.accountId).put("email", i.email).put("name", i.name).put("deviceId", i.deviceId))
            json.put("token", t)
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    override suspend fun token(): String? = lock.withLock {
        val blob = tokenBlob ?: return null
        val plain = withContext(Dispatchers.IO) { cipher.decrypt(Base64.decode(blob, Base64.NO_WRAP)) }
        if (plain == null) {
            // The key is gone (a restored phone, a reset Keystore): the token can't be used again, so this TV is signed out.
            forgetLocked()
            return null
        }
        String(plain, Charsets.UTF_8)
    }

    /** Saves a sign-in the server approved. */
    suspend fun signedIn(info: AccountInfo, token: String) = lock.withLock {
        withContext(Dispatchers.IO) {
            tokenBlob = Base64.encodeToString(cipher.encrypt(token.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
            _server.value = info.serverUrl
            _info.value = info
            save()
        }
    }

    /** Remembers the server address typed on this TV, or forgets it (null). */
    suspend fun saveServer(url: String?) = lock.withLock {
        withContext(Dispatchers.IO) { _server.value = url; save() }
    }

    override suspend fun rejected(wipe: Boolean) = forget(wipe)

    /**
     * Forgets the token and the account's details (the server address stays). With [wipe] the account sync's wipe runs
     * too: used when the server removed this TV, and when the person signs out and chooses to remove this TV's data.
     */
    suspend fun forget(wipe: Boolean) {
        lock.withLock { withContext(Dispatchers.IO) { forgetLocked() } }
        if (wipe) runCatching { this.wipe?.invoke() }.onFailure { Log.w("Sedate", "Wipe after sign-out failed", it) }
    }

    private fun forgetLocked() {
        tokenBlob = null
        _info.value = null
        save()
    }

    override fun onWipe(wipe: suspend () -> Unit) { this.wipe = wipe }
}
