package app.tiviate.data.account

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceSignInTest {
    private val server = MockWebServer().apply { start() }
    private val base = server.url("/").toString().trimEnd('/')
    private val client = AccountClient(OkHttpClient())
    private val waits = mutableListOf<Long>()
    private val flow = DeviceSignIn(client, "onn", "1", wait = { waits.add(it) }, failuresAllowed = 2)

    @After
    fun tearDown() = server.shutdown()

    private fun reply(code: Int, body: String) { server.enqueue(MockResponse().setResponseCode(code).setBody(body)) }
    private fun started(code: String, interval: Int = 3) =
        """{"device_code":"dc-$code","user_code":"ABCD2345","verification_uri":"https://tv/link","verification_uri_complete":"https://tv/link?code=ABCD2345","expires_in":600,"interval":$interval}"""
    private val approved = """{"status":"approved","token":"tok","device_id":"dev","account":{"id":"acc","email":"a@b.example","name":"Sam"}}"""

    @Test
    fun pollsAtTheServersPaceUntilApproved() = runBlocking {
        reply(200, started("1", interval = 4))
        reply(200, """{"status":"pending"}""")
        reply(200, """{"status":"pending"}""")
        reply(200, approved)
        val codes = mutableListOf<DeviceStart>()
        val o = flow.run(base) { codes.add(it) } as DeviceSignIn.Outcome.Approved
        assertEquals("tok", o.approved.token)
        assertEquals(1, codes.size)
        assertEquals(listOf(4000L, 4000L, 4000L), waits)
    }

    @Test
    fun slowDownRaisesTheIntervalForTheRestOfTheCode() = runBlocking {
        reply(200, started("1", interval = 3))
        reply(429, """{"error":"slow_down","interval":9}""")
        reply(200, """{"status":"pending"}""")
        reply(200, approved)
        flow.run(base) {}
        assertEquals(listOf(3000L, 9000L, 9000L), waits)
    }

    @Test
    fun expiredStartsAgainWithAFreshCode() = runBlocking {
        reply(200, started("1"))
        reply(200, """{"status":"expired"}""")
        reply(200, started("2"))
        reply(200, approved)
        val codes = mutableListOf<String>()
        val o = flow.run(base) { codes.add(it.deviceCode) }
        assertTrue(o is DeviceSignIn.Outcome.Approved)
        assertEquals(listOf("dc-1", "dc-2"), codes)
    }

    @Test
    fun deniedEndsTheFlow() = runBlocking {
        reply(200, started("1"))
        reply(200, """{"status":"denied"}""")
        assertEquals(DeviceSignIn.Outcome.Denied, flow.run(base) {})
    }

    @Test
    fun aServerThatNeverAnswersIsUnreachable() = runBlocking {
        reply(500, "")
        assertEquals(DeviceSignIn.Outcome.Unreachable, flow.run(base) {})
    }

    @Test
    fun aFewFailedPollsAreForgiven() = runBlocking {
        reply(200, started("1"))
        reply(500, ""); reply(500, "")
        reply(200, approved)
        assertTrue(flow.run(base) {} is DeviceSignIn.Outcome.Approved)
    }

    @Test
    fun manyFailedPollsInARowAreUnreachable() = runBlocking {
        reply(200, started("1"))
        repeat(3) { reply(500, "") }
        assertEquals(DeviceSignIn.Outcome.Unreachable, flow.run(base) {})
    }

    @Test
    fun aCodeStartedByThePhonePageIsPolledWithoutStartingAnother() = runBlocking {
        reply(200, approved)
        val first = DeviceStart("dc-first", "ABCD2345", "https://tv/link", "https://tv/link?code=ABCD2345", 600, 2)
        val o = flow.run(base, first) {}
        assertTrue(o is DeviceSignIn.Outcome.Approved)
        assertEquals("/v1/device/poll", server.takeRequest().requestUrl!!.encodedPath)
    }

    @Test
    fun connectChecksSavesAndStarts() = runBlocking {
        reply(200, """{"name":"Sedate TV server","api":1}""")
        reply(200, started("1"))
        var saved: String? = null
        val r = connectToServer(client, base, "onn", "1") { saved = it } as ConnectResult.Ok
        assertEquals(base, r.url)
        assertEquals(base, saved)
        assertEquals("https://tv/link?code=ABCD2345", r.start.verificationUriComplete)
    }

    @Test
    fun connectRefusesWhatIsNotAServer() = runBlocking {
        var saved: String? = null
        assertEquals(ConnectResult.BadAddress(ServerAddress.Problem.INSECURE), connectToServer(client, "http://example.com", "n", "1") { saved = it })
        assertEquals(ConnectResult.BadAddress(ServerAddress.Problem.EMPTY), connectToServer(client, " ", "n", "1") { saved = it })
        reply(200, """{"hello":"world"}""")
        assertEquals(ConnectResult.NoServer, connectToServer(client, base, "n", "1") { saved = it })
        assertEquals(null, saved)
    }
}
