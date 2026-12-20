package app.tiviate.data.account

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** The Keystore can't run on the JVM: a fake cipher (reverses the bytes, refuses when told) stands in for it. */
private class FakeCipher : TokenCipher {
    var broken = false
    override fun encrypt(plain: ByteArray) = plain.reversedArray() + byteArrayOf(1)
    override fun decrypt(blob: ByteArray): ByteArray? = if (broken) null else blob.copyOf(blob.size - 1).reversedArray()
}

@RunWith(AndroidJUnit4::class)
class AccountStoreTest {
    private val dir = File.createTempFile("sedate-account", "").also { it.delete(); it.mkdirs() }
    private val file = File(dir, "account.json")
    private val cipher = FakeCipher()
    private val info = AccountInfo("https://tv.example.com", "acc1", "a@b.example", "Sam", "dev1")

    @After
    fun tearDown() { dir.deleteRecursively() }

    @Test
    fun startsSignedOut() = runBlocking {
        val store = AccountStore(file, cipher)
        assertNull(store.info.value)
        assertNull(store.token())
        assertNull(store.savedServer.value)
    }

    @Test
    fun signInIsKeptAndTheTokenIsNotInThePlainFile() = runBlocking {
        val store = AccountStore(file, cipher)
        store.signedIn(info, "secret-token-123")
        assertEquals(info, store.info.value)
        assertEquals("secret-token-123", store.token())
        assertFalse("the token must not be readable in the file", file.readText().contains("secret-token-123"))
        // A new run of the app reads it back.
        val again = AccountStore(file, cipher)
        assertEquals(info, again.info.value)
        assertEquals("secret-token-123", again.token())
        assertEquals("https://tv.example.com", again.savedServer.value)
    }

    @Test
    fun rejectedWithoutWipeForgetsTheAccountButKeepsTheServer() = runBlocking {
        val store = AccountStore(file, cipher)
        var wiped = 0
        store.onWipe { wiped++ }
        store.signedIn(info, "t")
        store.rejected(wipe = false)
        assertNull(store.info.value)
        assertNull(store.token())
        assertEquals(0, wiped)
        assertEquals("https://tv.example.com", store.savedServer.value)
        assertNull(AccountStore(file, cipher).info.value)
    }

    @Test
    fun rejectedWithWipeRunsTheRegisteredWipeAfterForgetting() = runBlocking {
        val store = AccountStore(file, cipher)
        var tokenSeenByWipe: String? = "unset"
        store.onWipe { tokenSeenByWipe = store.token() }
        store.signedIn(info, "t")
        store.rejected(wipe = true)
        assertNull(store.info.value)
        assertNull("the token is gone before the wipe runs", tokenSeenByWipe)
    }

    @Test
    fun aFailingWipeStillSignsOut() = runBlocking {
        val store = AccountStore(file, cipher)
        store.onWipe { error("disk full") }
        store.signedIn(info, "t")
        store.forget(wipe = true)
        assertNull(store.info.value)
    }

    @Test
    fun aTokenThatCantBeDecryptedMeansSignedOut() = runBlocking {
        val store = AccountStore(file, cipher)
        store.signedIn(info, "t")
        cipher.broken = true
        assertNull(store.token())
        assertNull(store.info.value)
        assertNull(AccountStore(file, cipher).info.value)
    }

    @Test
    fun theServerAddressIsKeptAcrossSignOutAndCanBeForgotten() = runBlocking {
        val store = AccountStore(file, cipher)
        store.saveServer("https://one.example.com")
        assertEquals("https://one.example.com", AccountStore(file, cipher).savedServer.value)
        store.saveServer(null)
        assertNull(AccountStore(file, cipher).savedServer.value)
    }

    @Test
    fun aDamagedFileIsSignedOutNotACrash() {
        file.writeText("{not json")
        val store = AccountStore(file, cipher)
        assertNull(store.info.value)
    }
}
