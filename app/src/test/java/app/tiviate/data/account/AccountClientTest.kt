package app.tiviate.data.account

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccountClientTest {
    private val server = MockWebServer().apply { start() }
    private val base = server.url("/").toString().trimEnd('/')
    private val client = AccountClient(OkHttpClient())

    @After
    fun tearDown() = server.shutdown()

    private fun reply(code: Int, body: String) { server.enqueue(MockResponse().setResponseCode(code).setBody(body)) }

    private fun poll() = runBlocking { client.poll(base, "dc") }

    @Test
    fun infoSaysWhetherTheAddressIsASedateServer() = runBlocking {
        reply(200, """{"name":"Sedate TV server","api":1,"server_version":"0.1.0","sign_up":false}""")
        assertTrue(client.isServer(base))
        assertEquals("/v1/info", server.takeRequest().requestUrl!!.encodedPath)
        reply(200, """{"name":"Something else","api":1}""")
        assertFalse(client.isServer(base))
        reply(200, "<html>hello</html>")
        assertFalse(client.isServer(base))
        reply(404, "")
        assertFalse(client.isServer(base))
    }

    @Test
    fun unreachableServerIsNotAServer() = runBlocking {
        server.shutdown()
        assertFalse(client.isServer(base))
        assertNull(client.start(base, "onn", "1"))
        assertEquals(PollResult.Failed, client.poll(base, "dc"))
        assertEquals(AccountResult.Failed, client.account(base, "t"))
        assertEquals(SignOutResult.Failed, client.signOut(base, "t"))
    }

    @Test
    fun startParsesTheCodeAndSendsTheDevice() = runBlocking {
        reply(200, """{"device_code":"dc-secret","user_code":"K7QM4T2P","verification_uri":"https://tv.example.com/link","verification_uri_complete":"https://tv.example.com/link?code=K7QM4T2P","expires_in":600,"interval":3}""")
        val s = client.start(base, "onn 4K Pro", "0.9.7")!!
        assertEquals("dc-secret", s.deviceCode)
        assertEquals("K7QM-4T2P", s.displayCode)
        assertEquals("https://tv.example.com/link?code=K7QM4T2P", s.verificationUriComplete)
        assertEquals(600, s.expiresInSec)
        assertEquals(3, s.intervalSec)
        val sent = server.takeRequest()
        assertEquals("POST", sent.method)
        assertEquals("/v1/device/start", sent.requestUrl!!.encodedPath)
        val body = sent.body.readUtf8()
        assertTrue(body.contains("\"device_name\":\"onn 4K Pro\"") && body.contains("\"platform\":\"android-tv\"") && body.contains("\"app_version\":\"0.9.7\""))
    }

    @Test
    fun startRefusesBadAnswers() = runBlocking {
        reply(429, """{"error":"slow_down"}""")
        assertNull(client.start(base, "n", "1"))
        reply(200, "not json")
        assertNull(client.start(base, "n", "1"))
        // The phone would be sent to a link that isn't a web address.
        reply(200, """{"device_code":"d","user_code":"K7QM4T2P","verification_uri":"https://a/link","verification_uri_complete":"javascript:alert(1)","expires_in":600,"interval":3}""")
        assertNull(client.start(base, "n", "1"))
    }

    @Test
    fun pollPending() { reply(200, """{"status":"pending"}"""); assertEquals(PollResult.Pending, poll()) }

    @Test
    fun pollDeniedAndExpired() {
        reply(200, """{"status":"denied"}"""); assertEquals(PollResult.Denied, poll())
        reply(200, """{"status":"expired"}"""); assertEquals(PollResult.Expired, poll())
    }

    @Test
    fun pollApproved() {
        reply(200, """{"status":"approved","token":"tok123","device_id":"dev1","account":{"id":"acc1","email":"a@b.example","name":"Sam"}}""")
        val r = poll() as PollResult.Approved
        assertEquals("tok123", r.token)
        assertEquals("dev1", r.deviceId)
        assertEquals("acc1", r.accountId)
        assertEquals("a@b.example", r.email)
        assertEquals("Sam", r.name)
    }

    @Test
    fun pollSlowDownIsHttp429WithTheNewInterval() {
        reply(429, """{"error":"slow_down","interval":8}""")
        assertEquals(PollResult.SlowDown(8), poll())
        reply(429, "")
        assertEquals(PollResult.SlowDown(10), poll())
    }

    @Test
    fun pollGarbageIsAFailureNotACrash() {
        reply(200, """{"status":"surprise"}"""); assertEquals(PollResult.Failed, poll())
        reply(200, """{"status":"approved","token":"","device_id":"d","account":{"id":"a","email":"e"}}"""); assertEquals(PollResult.Failed, poll())
        reply(200, """{"status":"approved"}"""); assertEquals(PollResult.Failed, poll())
        reply(500, "oops"); assertEquals(PollResult.Failed, poll())
        reply(200, "<html>"); assertEquals(PollResult.Failed, poll())
    }

    @Test
    fun pollSendsOnlyTheDeviceCodeAndNoBearer() {
        reply(200, """{"status":"pending"}""")
        poll()
        val sent = server.takeRequest()
        assertEquals("""{"device_code":"dc"}""", sent.body.readUtf8())
        assertNull(sent.getHeader("Authorization"))
    }

    @Test
    fun accountUsesTheBearerToken() = runBlocking {
        reply(200, """{"account":{"id":"acc1","email":"a@b.example","name":"Sam"},"device":{"id":"dev1","name":"onn"}}""")
        val r = client.account(base, "tok") as AccountResult.Ok
        assertEquals("a@b.example", r.email)
        assertEquals("dev1", r.deviceId)
        assertEquals("Bearer tok", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun revokedTokenAsksForAWipe() = runBlocking {
        reply(401, """{"error":"revoked","wipe":true}""")
        assertEquals(AccountResult.Rejected(wipe = true), client.account(base, "t"))
        reply(401, """{"error":"signed_out"}""")
        assertEquals(AccountResult.Rejected(wipe = false), client.account(base, "t"))
        reply(401, """{"error":"invalid"}""")
        assertEquals(SignOutResult.Rejected(wipe = false), client.signOut(base, "t"))
    }

    @Test
    fun signOutPostsWithTheToken() = runBlocking {
        reply(200, """{"ok":true}""")
        assertEquals(SignOutResult.Done, client.signOut(base, "tok"))
        val sent = server.takeRequest()
        assertEquals("POST", sent.method)
        assertEquals("/v1/device/signout", sent.requestUrl!!.encodedPath)
        assertEquals("Bearer tok", sent.getHeader("Authorization"))
    }

    @Test
    fun redirectsAreNotFollowed() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "http://127.0.0.1:1/elsewhere"))
        assertEquals(AccountResult.Failed, client.account(base, "secret"))
        assertEquals(1, server.requestCount)
    }
}
