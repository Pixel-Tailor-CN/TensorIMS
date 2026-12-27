package app.mystery0.ims.tensor.ai

import java.net.URI

@ConsistentCopyVisibility
data class AiEndpoint internal constructor(val baseUrl: String, val isLan: Boolean) {
    val isCleartextLan get() = isLan && baseUrl.startsWith("http://")
    fun requiresLocalNetworkPermission(sdkInt: Int) = isLan && sdkInt >= 37
    fun requiresKeyWarning(apiKey: String) = isCleartextLan && apiKey.isNotEmpty()
}

object AiEndpointValidator {
    fun validateAndNormalize(rawBaseUrl: String): AiEndpoint {
        val raw = rawBaseUrl.trim()
        require(raw.length in 1..2048 && '\\' !in raw && raw.none { it.isISOControl() })
        val uri = runCatching { URI(raw).parseServerAuthority() }.getOrNull()
        require(uri != null && uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null)
        val host = requireNotNull(uri.host).lowercase()
        val scheme = requireNotNull(uri.scheme).lowercase()
        require(uri.port == -1 || uri.port in 1..65535)
        require(uri.rawAuthority.equals(host + if (uri.port == -1) "" else ":${uri.port}", true))
        val loopback = host in setOf("localhost", "127.0.0.1", "[::1]")
        // 不根据 DNS 解析结果放宽明文限制，也不接受八进制、整数或缩写 IPv4。
        val octets = host.split('.').mapNotNull { it.toIntOrNull() }
        val ipv4 = octets.size == 4 && octets.all { it in 0..255 } && octets.joinToString(".") == host
        if (host.all { it in '0'..'9' || it == '.' }) require(ipv4)
        val lan = ipv4 && (octets[0] == 10 || octets[0] == 172 && octets[1] in 16..31 ||
            octets[0] == 192 && octets[1] == 168)
        require(scheme == "https" || scheme == "http" && (loopback || lan))
        val port = if (uri.port == -1 || uri.port == (if (scheme == "https") 443 else 80)) "" else ":${uri.port}"
        val path = uri.rawPath.trimEnd('/').removeSuffix("/chat/completions").trimEnd('/')
        require(!path.endsWith("/chat/completions"))
        require(path.split('/').none { it == "." || it == ".." } && '%' !in path && "//" !in path)
        return AiEndpoint("$scheme://$host$port$path", lan)
    }
}
