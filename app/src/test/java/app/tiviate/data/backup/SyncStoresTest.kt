package app.tiviate.data.backup

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Where a synced setup is kept: WebDAV, the viewer's own Google Drive, another device on the Wi-Fi. */
@RunWith(AndroidJUnit4::class)
class SyncStoresTest {
    private val server = MockWebServer().apply { start() }
    private val http = OkHttpClient()

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun webDavKeepsTheSetupInOneFileWithTheViewersLogin() = runBlocking {
        val store = WebDavStore(http, server.url("/dav/Tiviate").toString(), "amit", "pw")
        server.enqueue(MockResponse().setResponseCode(404))
        assertNull("nothing there yet", store.read())
        server.enqueue(MockResponse().setResponseCode(201))
        store.write("""{"a":1}""")
        server.enqueue(MockResponse().setBody("""{"a":1}"""))
        assertEquals("""{"a":1}""", store.read())

        val get = server.takeRequest()
        assertEquals("/dav/Tiviate/tiviate-sync.json", get.path)
        assertTrue(get.getHeader("Authorization")!!.startsWith("Basic "))
        val put = server.takeRequest()
        assertEquals("PUT" to """{"a":1}""", put.method to put.body.readUtf8())
    }

    @Test
    fun webDavRefusingTheLoginIsAFailureNotAnEmptyFolder() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        assertTrue(runCatching { WebDavStore(http, server.url("/dav").toString(), "amit", "wrong").read() }.isFailure)
    }

    @Test
    fun googleDriveSignsInWithACodeAndKeepsTheSetupInTheAppFolder() = runBlocking {
        val base = server.url("/").toString().trimEnd('/')
        val auth = DriveAuth(http, "client.apps.googleusercontent.com", "secret", oauthBase = base)
        server.enqueue(MockResponse().setBody("""{"device_code":"dc","user_code":"ABCD-EFGH","verification_url":"https://www.google.com/device","expires_in":1800,"interval":5}"""))
        val code = auth.start()
        assertEquals("ABCD-EFGH" to "https://www.google.com/device", code.userCode to code.url)
        server.enqueue(MockResponse().setResponseCode(428).setBody("""{"error":"authorization_pending"}"""))
        assertNull("still waiting for the viewer", auth.poll(code))
        server.enqueue(MockResponse().setBody("""{"access_token":"at","refresh_token":"rt","expires_in":3600}"""))
        assertEquals("rt", auth.poll(code))
        val deviceRequest = server.takeRequest().body.readUtf8()
        assertTrue(deviceRequest, deviceRequest.contains("drive.appdata"))
        server.takeRequest(); server.takeRequest()

        val drive = DriveStore(http, auth, "rt", driveBase = base)
        server.enqueue(MockResponse().setBody("""{"access_token":"at2","expires_in":3600}""")) // refresh
        server.enqueue(MockResponse().setBody("""{"files":[]}"""))
        assertNull(drive.read())
        server.enqueue(MockResponse().setBody("""{"files":[]}"""))
        server.enqueue(MockResponse().setBody("""{"id":"f1"}"""))
        drive.write("""{"b":2}""")
        server.enqueue(MockResponse().setBody("""{"files":[{"id":"f1"}]}"""))
        server.enqueue(MockResponse().setBody("""{"b":2}"""))
        assertEquals("""{"b":2}""", drive.read())

        assertTrue(server.takeRequest().body.readUtf8().contains("grant_type=refresh_token"))
        val list = server.takeRequest()
        assertTrue(list.path!!, list.path!!.contains("spaces=appDataFolder"))
        assertEquals("Bearer at2", list.getHeader("Authorization"))
        server.takeRequest()
        val upload = server.takeRequest()
        assertTrue(upload.path!!, upload.path!!.startsWith("/upload/drive/v3/files"))
        val body = upload.body.readUtf8()
        assertTrue(body, body.contains("appDataFolder") && body.contains("tiviate-sync.json") && body.contains("""{"b":2}"""))
    }

    @Test
    fun anotherDeviceOnTheWifiAnswersWithItsCode() = runBlocking {
        val store = LanStore(http, server.url("/").toString().trimEnd('/'), "4821", "tv")
        server.enqueue(MockResponse().setBody("""{"c":3}"""))
        server.enqueue(MockResponse().setBody("{}")) // sync_id: an older version without an install id
        assertEquals("""{"c":3}""", store.read())
        server.enqueue(MockResponse().setBody("""{"ok":true}"""))
        store.write("""{"c":4}""")
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"ok":false}"""))
        assertTrue("a wrong code fails", runCatching { store.read() }.isFailure)

        val get = server.takeRequest()
        assertEquals("/api", get.path)
        assertEquals(mapOf("code" to "4821", "action" to "sync_get"), app.tiviate.data.PhoneLink.parseForm(get.body.readUtf8()))
        assertEquals("sync_id", app.tiviate.data.PhoneLink.parseForm(server.takeRequest().body.readUtf8())["action"])
        val put = app.tiviate.data.PhoneLink.parseForm(server.takeRequest().body.readUtf8())
        assertEquals("sync_put" to """{"c":4}""", put["action"] to put["data"])
        assertEquals("lan:tv", store.id)
    }
}
