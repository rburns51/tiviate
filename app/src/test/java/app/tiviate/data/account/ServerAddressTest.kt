package app.tiviate.data.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerAddressTest {
    private fun ok(input: String) = (ServerAddress.parse(input) as ServerAddress.Result.Ok).url
    private fun bad(input: String) = (ServerAddress.parse(input) as ServerAddress.Result.Bad).problem

    @Test
    fun noSchemeMeansHttps() {
        assertEquals("https://tv.example.com", ok("tv.example.com"))
        assertEquals("https://tv.example.com", ok("  TV.Example.com/  "))
        assertEquals("https://tv.example.com:8443", ok("tv.example.com:8443"))
    }

    @Test
    fun trailingSlashesAndDefaultPortsAreDropped() {
        assertEquals("https://tv.example.com", ok("https://tv.example.com/"))
        assertEquals("https://tv.example.com", ok("https://tv.example.com:443"))
        assertEquals("https://example.com/sedate", ok("https://example.com/sedate/"))
    }

    @Test
    fun emptyAndBrokenAddressesAreRefused() {
        assertEquals(ServerAddress.Problem.EMPTY, bad(""))
        assertEquals(ServerAddress.Problem.EMPTY, bad("   "))
        assertEquals(ServerAddress.Problem.INVALID, bad("tv example.com"))
        assertEquals(ServerAddress.Problem.INVALID, bad("ftp://tv.example.com"))
        assertEquals(ServerAddress.Problem.INVALID, bad("javascript://x"))
        assertEquals(ServerAddress.Problem.INVALID, bad("https://"))
        assertEquals(ServerAddress.Problem.INVALID, bad("https://user:pw@tv.example.com"))
        assertEquals(ServerAddress.Problem.INVALID, bad("https://tv.example.com/?a=1"))
    }

    @Test
    fun plainHttpOnlyOnTheHomeNetwork() {
        assertEquals(ServerAddress.Problem.INSECURE, bad("http://tv.example.com"))
        assertEquals(ServerAddress.Problem.INSECURE, bad("http://8.8.8.8:8787"))
        assertEquals(ServerAddress.Problem.INSECURE, bad("http://172.32.0.1"))
        assertEquals(ServerAddress.Problem.INSECURE, bad("http://192.169.1.1"))
        assertEquals("http://192.168.1.20:8787", ok("http://192.168.1.20:8787"))
        assertEquals("http://10.0.2.2:8787", ok("http://10.0.2.2:8787"))
        assertEquals("http://172.16.5.4", ok("http://172.16.5.4"))
        assertEquals("http://localhost:8787", ok("http://localhost:8787"))
        assertEquals("http://127.0.0.1:8787", ok("http://127.0.0.1:8787"))
        assertEquals("http://nas.local:8787", ok("http://nas.local:8787"))
        assertEquals("http://[::1]:8787", ok("http://[::1]:8787"))
    }

    @Test
    fun privateHostRules() {
        assertTrue(ServerAddress.isPrivateHost("169.254.1.1"))
        assertTrue(ServerAddress.isPrivateHost("fd12::1"))
        assertFalse(ServerAddress.isPrivateHost("2001:db8::1"))
        assertFalse(ServerAddress.isPrivateHost("localhost.example.com"))
        assertFalse(ServerAddress.isPrivateHost("999.1.1.1"))
    }

    @Test
    fun displayDropsTheScheme() {
        assertEquals("tv.example.com", ServerAddress.display("https://tv.example.com"))
        assertEquals("192.168.1.20:8787", ServerAddress.display("http://192.168.1.20:8787"))
    }
}
