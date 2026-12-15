package com.ilya.tvstream.shared.protocol

data class LanQrConnectTarget(
    val host: String,
    val port: Int = WaveBridgeConnectUri.DEFAULT_PORT,
    val tvName: String? = null
) {
    fun formattedHostPort(): String =
        if (port == WaveBridgeConnectUri.DEFAULT_PORT) host else "$host:$port"
}

/**
 * Strict validator/builder for `wavebridge://connect?host=<ip>&port=47820&name=<tvName>` QR/deep links.
 * Pure Kotlin (no android.net.Uri dependency) so unit tests verify every security boundary directly.
 */
object WaveBridgeConnectUri {
    const val SCHEME = "wavebridge"
    const val HOST = "connect"
    const val DEFAULT_PORT = 47820
    const val MAX_URI_LENGTH = 512
    const val MAX_NAME_LENGTH = 64

    private val IPV4_REGEX = Regex(
        "^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$"
    )

    fun parseLanHostAndPort(
        rawInput: String?,
        defaultPort: Int = DEFAULT_PORT
    ): Pair<String, Int>? {
        val trimmed = rawInput?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() || it == '/' || it < ' ' }) return null
        val colonCount = trimmed.count { it == ':' }
        val hostPart: String
        val portPart: Int
        if (colonCount == 1) {
            val idx = trimmed.indexOf(':')
            hostPart = trimmed.substring(0, idx).trim()
            val parsedPort = trimmed.substring(idx + 1).trim().toIntOrNull() ?: return null
            if (parsedPort !in 1..65535) return null
            portPart = parsedPort
        } else if (colonCount == 0) {
            if (defaultPort !in 1..65535) return null
            hostPart = trimmed
            portPart = defaultPort
        } else {
            return null
        }
        if (hostPart.isEmpty()) return null
        val hostOk = if (hostPart.any { it.isDigit() } && hostPart.count { it == '.' } == 3) {
            IPV4_REGEX.matches(hostPart)
        } else {
            hostPart.all { it.isLetterOrDigit() || it == '-' || it == '.' } &&
                !hostPart.startsWith('.') &&
                !hostPart.endsWith('.')
        }
        return if (hostOk) hostPart to portPart else null
    }

    fun buildUri(
        host: String,
        port: Int = DEFAULT_PORT,
        name: String? = null
    ): String? {
        val parsed = parseLanHostAndPort(host, port) ?: return null
        val cleanHost = parsed.first
        val cleanPort = parsed.second
        val cleanName = sanitizeTvName(name)
        val sb = StringBuilder(96)
        sb.append(SCHEME).append("://").append(HOST)
        sb.append("?host=").append(percentEncode(cleanHost))
        sb.append("&port=").append(cleanPort)
        if (!cleanName.isNullOrEmpty()) {
            sb.append("&name=").append(percentEncode(cleanName))
        }
        val built = sb.toString()
        return if (built.length <= MAX_URI_LENGTH) built else {
            // Trim name if URI somehow approaches MAX_URI_LENGTH with multi-byte UTF-8
            val base = "$SCHEME://$HOST?host=${percentEncode(cleanHost)}&port=$cleanPort"
            if (base.length <= MAX_URI_LENGTH) base else null
        }
    }

    fun parse(rawInput: String?): LanQrConnectTarget? {
        val raw = rawInput?.trim() ?: return null
        if (raw.isEmpty() || raw.length > MAX_URI_LENGTH) return null
        if (raw.any { it < ' ' || it == '\u007F' }) return null

        val schemeEnd = raw.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = raw.substring(0, schemeEnd)
        if (!scheme.equals(SCHEME, ignoreCase = true)) return null

        val rest = raw.substring(schemeEnd + 3)
        val qIdx = rest.indexOf('?')
        val authorityAndPath = if (qIdx >= 0) rest.substring(0, qIdx) else rest
        val query = if (qIdx >= 0) rest.substring(qIdx + 1) else return null
        if (query.contains('#')) {
            // Strip any harmless trailing fragment? Better fail closed if fragment contains garbage or split carefully:
        }
        val cleanQuery = query.substringBefore('#')
        val normalizedAuthority = authorityAndPath.trimEnd('/')
        if (!normalizedAuthority.equals(HOST, ignoreCase = true)) return null

        var hostParam: String? = null
        var portParam: String? = null
        var nameParam: String? = null

        for (pair in cleanQuery.split('&')) {
            if (pair.isEmpty()) continue
            val eqIdx = pair.indexOf('=')
            val keyRaw = if (eqIdx >= 0) pair.substring(0, eqIdx) else pair
            val valRaw = if (eqIdx >= 0) pair.substring(eqIdx + 1) else ""
            val key = percentDecode(keyRaw) ?: return null
            val value = percentDecode(valRaw) ?: return null
            when (key.lowercase()) {
                "host" -> hostParam = value
                "port" -> portParam = value
                "name" -> nameParam = value
            }
        }

        val rawHost = hostParam?.trim().orEmpty()
        if (rawHost.isEmpty()) return null

        val port = if (portParam.isNullOrBlank()) {
            DEFAULT_PORT
        } else {
            val p = portParam.trim().toIntOrNull() ?: return null
            if (p !in 1..65535) return null
            p
        }

        val hostOnlyParsed = parseLanHostAndPort(rawHost, port) ?: return null
        if (!portParam.isNullOrBlank() && rawHost.contains(':') && hostOnlyParsed.second != port) {
            return null
        }

        return LanQrConnectTarget(
            host = hostOnlyParsed.first,
            port = hostOnlyParsed.second,
            tvName = sanitizeTvName(nameParam)
        )
    }

    /**
     * Convenience parser for phone QR scanner / manual paste dialog:
     * accepts either `wavebridge://connect?...` or plain `host[:port]`.
     */
    fun parseQrOrHostInput(rawInput: String?): LanQrConnectTarget? {
        val raw = rawInput?.trim() ?: return null
        if (raw.isEmpty() || raw.length > MAX_URI_LENGTH) return null
        if (raw.contains("://")) {
            return parse(raw)
        }
        val parsed = parseLanHostAndPort(raw, DEFAULT_PORT) ?: return null
        return LanQrConnectTarget(host = parsed.first, port = parsed.second, tvName = null)
    }

    fun sanitizeTvName(rawName: String?): String? {
        if (rawName.isNullOrBlank()) return null
        val cleaned = buildString(rawName.length) {
            var lastSpace = true
            for (ch in rawName) {
                if (ch < ' ' || ch == '\u007F') continue
                if (ch.isWhitespace()) {
                    if (!lastSpace) {
                        append(' ')
                        lastSpace = true
                    }
                } else {
                    append(ch)
                    lastSpace = false
                }
            }
        }.trim()
        if (cleaned.isEmpty()) return null
        return if (cleaned.length <= MAX_NAME_LENGTH) cleaned else cleaned.substring(0, MAX_NAME_LENGTH).trimEnd()
    }

    private fun percentEncode(value: String): String {
        val bytes = value.encodeToByteArray()
        val sb = StringBuilder(bytes.size)
        for (b in bytes) {
            val code = b.toInt() and 0xFF
            val ch = code.toChar()
            if ((ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9') || ch == '-' || ch == '.' || ch == '_' || ch == '~') {
                sb.append(ch)
            } else {
                sb.append('%')
                val hex = code.toString(16).uppercase()
                if (hex.length == 1) sb.append('0')
                sb.append(hex)
            }
        }
        return sb.toString()
    }

    private fun percentDecode(value: String): String? {
        val out = ByteArray(value.length)
        var outIdx = 0
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            when {
                ch == '+' -> {
                    out[outIdx++] = ' '.code.toByte()
                    i++
                }
                ch == '%' -> {
                    if (i + 2 >= value.length) return null
                    val hi = Character.digit(value[i + 1], 16)
                    val lo = Character.digit(value[i + 2], 16)
                    if (hi < 0 || lo < 0) return null
                    out[outIdx++] = ((hi shl 4) or lo).toByte()
                    i += 3
                }
                ch.code <= 0x7F -> {
                    out[outIdx++] = ch.code.toByte()
                    i++
                }
                else -> {
                    val utf8 = value.substring(i, i + 1).encodeToByteArray()
                    // For simplicity if literal non-ASCII slipped into input string cleanly
                    val decodedSoFar = out.copyOf(outIdx).decodeToString()
                    val rest = value.substring(i)
                    val decodedRest = buildString {
                        append(decodedSoFar)
                        var j = i
                        val tmp = ByteArray(value.length - i)
                        var tmpIdx = 0
                        while (j < value.length) {
                            val c = value[j]
                            if (c == '+') {
                                tmp[tmpIdx++] = ' '.code.toByte()
                                j++
                            } else if (c == '%') {
                                if (j + 2 >= value.length) return null
                                val h = Character.digit(value[j + 1], 16)
                                val l = Character.digit(value[j + 2], 16)
                                if (h < 0 || l < 0) return null
                                tmp[tmpIdx++] = ((h shl 4) or l).toByte()
                                j += 3
                            } else if (c.code <= 0x7F) {
                                tmp[tmpIdx++] = c.code.toByte()
                                j++
                            } else {
                                if (tmpIdx > 0) {
                                    append(tmp.copyOf(tmpIdx).decodeToString())
                                    tmpIdx = 0
                                }
                                append(c)
                                j++
                            }
                        }
                        if (tmpIdx > 0) append(tmp.copyOf(tmpIdx).decodeToString())
                    }
                    return decodedRest
                }
            }
        }
        return out.copyOf(outIdx).decodeToString()
    }
}
