package app.mystery0.ims.tensor.ai

import org.junit.Assert.*
import org.junit.Test


class AiEndpointValidatorTest {

    private fun parse(url: String) = AiEndpointValidator.validateAndNormalize(url)
    private fun reject(url: String) {
        assertThrows(url, IllegalArgumentException::class.java) { parse(url) }
    }
    private fun rejectHttp(vararg hosts: String) = hosts.forEach { reject("http://$it") }

    @Test
    fun normalizesCompletionEndpoint() {
        assertEquals("https://example.com/v1", parse(" HTTPS://Example.COM:443/v1/chat/completions/ ").baseUrl)
        for (port in listOf(":80", ":11434")) {
            val url = "http://192.168.1.10$port/v1/chat/completions/"
            assertEquals("http://192.168.1.10" + port.removeSuffix(":80") + "/v1", parse(url).baseUrl)
        }
    }

    @Test
    fun keepsReverseProxyPrefix() {
        assertEquals("https://example.com/v1beta/openai", parse("https://example.com/v1beta/openai/").baseUrl)
    }

    @Test
    fun allowsExplicitLoopbackHttp() {
        for (host in listOf("localhost", "127.0.0.1", "[::1]")) {
            val endpoint = parse("http://$host")
            assertFalse(endpoint.requiresLocalNetworkPermission(37))
            assertFalse(endpoint.isCleartextLan)
        }
    }

    @Test
    fun allowsCanonicalPrivateIpv4() {
        for (ip in listOf("10.0.0.1", "172.16.0.1", "172.31.255.254", "192.168.1.10")) {
            assertTrue(parse("http://$ip").isCleartextLan)
        }
    }

    @Test
    fun rejectsAdjacentPublicNetworks() {
        rejectHttp("172.15.255.255", "172.32.0.0", "172.32.0.1", "192.169.0.1", "169.254.1.1", "100.64.0.1", "0.0.0.0", "[::]")
    }

    @Test
    fun rejectsDnsRebindingCandidates() {
        rejectHttp("router.local", "192.168.1.1.example.com", "localhost.example.org")
    }

    @Test
    fun rejectsAmbiguousIpv4Spelling() {
        rejectHttp("127.1", "2130706433", "0x7f000001", "010.0.0.1", "192.168.0.256")
    }

    @Test
    fun rejectsCredentialAndQueryComponents() {
        for (part in listOf("user:pw@example.org", "example.org?q=x", "example.org#", "example.org?", "example.org#foo")) {
            reject("https://$part")
        }
    }

    @Test
    fun rejectsMalformedAuthorityAndPath() {
        for (url in listOf("https://a:0", "https://a:65536", "https://a\\b", "https://a/\nx",
            "https://a/../x", "https://a/%2f", "ftp://example.com", "file:///tmp/q")) reject(url)
    }

    @Test
    fun checksLocalPermissionBySdk() {
        for (scheme in listOf("http", "https")) {
            val endpoint = parse("$scheme://10.0.0.1")
            assertFalse(endpoint.requiresLocalNetworkPermission(36))
            assertTrue(endpoint.requiresLocalNetworkPermission(37))
        }
        assertFalse(parse("https://example.org").requiresLocalNetworkPermission(37))
    }

    @Test
    fun warnsOnlyForCleartextLanWithKey() {
        val lan = parse("http://10.0.0.1")
        assertTrue(lan.requiresKeyWarning("key"))
        assertFalse(lan.requiresKeyWarning(""))
        assertFalse(parse("https://10.0.0.1").requiresKeyWarning("key"))
        assertFalse(parse("http://localhost").requiresKeyWarning("key"))
    }
}
