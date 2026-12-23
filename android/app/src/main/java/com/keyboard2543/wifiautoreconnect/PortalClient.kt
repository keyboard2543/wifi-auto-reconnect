package com.keyboard2543.wifiautoreconnect

import android.net.Network
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

data class SessionTimeLeft(val raw: String, val seconds: Int)

data class ReconnectResult(val online: Boolean, val timeLeft: SessionTimeLeft?)

object PortalClient {

    fun isPortalReachable(host: String, wifiNetwork: Network?, timeoutMs: Int = 1500): Boolean {
        return try {
            val socket: Socket = wifiNetwork?.socketFactory?.createSocket() ?: Socket()
            socket.use {
                it.connect(InetSocketAddress(host, 80), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun openConn(urlStr: String, wifiNetwork: Network?, timeoutMs: Int = 4000): HttpURLConnection {
        val url = URL(urlStr)
        val conn = (wifiNetwork?.openConnection(url) ?: url.openConnection()) as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.useCaches = false
        return conn
    }

    fun isInternetOnline(wifiNetwork: Network?): Boolean {
        try {
            val conn = openConn("http://connectivitycheck.gstatic.com/generate_204", wifiNetwork, 3000)
            conn.instanceFollowRedirects = false
            val code = conn.responseCode
            conn.disconnect()
            if (code == 204) return true
        } catch (_: Exception) {}

        try {
            val conn = openConn("http://www.msftconnecttest.com/connecttest.txt", wifiNetwork, 3000)
            conn.instanceFollowRedirects = false
            val code = conn.responseCode
            val body = if (code == 200) conn.inputStream.bufferedReader().use { it.readText() } else ""
            conn.disconnect()
            if (code == 200 && body.contains("Microsoft Connect Test")) return true
        } catch (_: Exception) {}

        return false
    }

    fun getSessionTimeLeft(host: String, wifiNetwork: Network?): SessionTimeLeft? {
        return try {
            val conn = openConn("http://$host/status", wifiNetwork, 4000)
            conn.instanceFollowRedirects = true
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val regex = Regex("""Connected\s*/\s*left</td>\s*<td>[^/]+/\s*([^<\s]+)\s*</td>""", RegexOption.IGNORE_CASE)
            val match = regex.find(body) ?: return null
            val raw = match.groupValues[1].trim()
            val sec = parseMikroTikDuration(raw) ?: return null
            SessionTimeLeft(raw, sec)
        } catch (_: Exception) {
            null
        }
    }

    fun parseMikroTikDuration(text: String): Int? {
        val trimmed = text.trim()
        val regex = Regex("""^(?:(\d+)w)?(?:(\d+)d)?(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s)?$""")
        val m = regex.matchEntire(trimmed) ?: return null
        val w = m.groupValues[1].toIntOrNull() ?: 0
        val d = m.groupValues[2].toIntOrNull() ?: 0
        val h = m.groupValues[3].toIntOrNull() ?: 0
        val min = m.groupValues[4].toIntOrNull() ?: 0
        val s = m.groupValues[5].toIntOrNull() ?: 0
        val total = w * 604800 + d * 86400 + h * 3600 + min * 60 + s
        return if (total > 0 || trimmed == "0s") total else null
    }

    private fun decodeOctalEscapes(input: String): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < input.length) {
            if (input[i] == '\\' && i + 3 < input.length) {
                val sub = input.substring(i + 1, i + 4)
                if (sub.all { it in '0'..'7' }) {
                    out.write(sub.toInt(8))
                    i += 4
                    continue
                }
            }
            out.write(input[i].code)
            i++
        }
        return out.toByteArray()
    }

    private fun computeChapHash(chapIdRaw: String, password: String, chapChallengeRaw: String): String {
        val md = MessageDigest.getInstance("MD5")
        md.update(decodeOctalEscapes(chapIdRaw))
        md.update(password.toByteArray(Charsets.US_ASCII))
        md.update(decodeOctalEscapes(chapChallengeRaw))
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun httpGetIgnore(url: String, wifiNetwork: Network?) {
        try {
            val conn = openConn(url, wifiNetwork, 4000)
            conn.responseCode
            conn.disconnect()
        } catch (_: Exception) {}
    }

    private fun performLogin(host: String, username: String, password: String, wifiNetwork: Network?) {
        val loginUrl = "http://$host/login"
        var passwordToSend = password
        var cookies = ""

        try {
            val getConn = openConn(loginUrl, wifiNetwork, 4000)
            getConn.instanceFollowRedirects = true
            val setCookies = getConn.headerFields["Set-Cookie"]
            if (!setCookies.isNullOrEmpty()) {
                cookies = setCookies.joinToString("; ") { it.substringBefore(";") }
            }
            val html = getConn.inputStream.bufferedReader().use { it.readText() }
            getConn.disconnect()

            val chapRegex = Regex("""hexMD5\('([^']*)'\s*\+\s*document\.login\.password\.value\s*\+\s*'([^']*)'\)""")
            val chapMatch = chapRegex.find(html)
            if (chapMatch != null) {
                passwordToSend = computeChapHash(chapMatch.groupValues[1], password, chapMatch.groupValues[2])
            }
        } catch (_: Exception) {}

        try {
            val postConn = openConn(loginUrl, wifiNetwork, 5000)
            postConn.requestMethod = "POST"
            postConn.doOutput = true
            postConn.instanceFollowRedirects = true
            postConn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            if (cookies.isNotEmpty()) {
                postConn.setRequestProperty("Cookie", cookies)
            }
            val form = "username=${URLEncoder.encode(username, "UTF-8")}" +
                "&password=${URLEncoder.encode(passwordToSend, "UTF-8")}" +
                "&dst=&popup=true"
            postConn.outputStream.use { it.write(form.toByteArray(Charsets.UTF_8)) }
            postConn.responseCode
            postConn.disconnect()
        } catch (_: Exception) {}
    }

    fun reconnect(
        host: String,
        username: String,
        password: String,
        wifiNetwork: Network?,
        forceLogoutFirst: Boolean
    ): ReconnectResult {
        if (forceLogoutFirst) {
            httpGetIgnore("http://$host/logout?", wifiNetwork)
        }

        performLogin(host, username, password, wifiNetwork)
        Thread.sleep(1000)

        if (isInternetOnline(wifiNetwork)) {
            return ReconnectResult(true, getSessionTimeLeft(host, wifiNetwork))
        }

        if (!forceLogoutFirst) {
            httpGetIgnore("http://$host/logout?", wifiNetwork)
            performLogin(host, username, password, wifiNetwork)
            Thread.sleep(1000)
            if (isInternetOnline(wifiNetwork)) {
                return ReconnectResult(true, getSessionTimeLeft(host, wifiNetwork))
            }
        }

        return ReconnectResult(false, null)
    }
}
