package com.collie.client.data

import android.content.Context
import android.net.Uri
import android.os.Build

data class ServerConfig(
    val primaryUrl: String = "",
    val lanUrl: String = "",
    val token: String = "",
    val deviceName: String = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
    val hubName: String = "Collie Hub",
    val allowInsecureTls: Boolean = true
) {
    val isPaired: Boolean
        get() = primaryUrl.isNotBlank() && token.isNotBlank()
}

data class ParsedPairingInput(
    val baseUrl: String = "",
    val pairCode: String = "",
    val directToken: String = ""
)

class ServerPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("collie_server_prefs", Context.MODE_PRIVATE)

    fun load(): ServerConfig {
        return ServerConfig(
            primaryUrl = prefs.getString("primary_url", "") ?: "",
            lanUrl = prefs.getString("lan_url", "") ?: "",
            token = prefs.getString("token", "") ?: "",
            deviceName = prefs.getString("device_name", null)
                ?: "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Android 手机" },
            hubName = prefs.getString("hub_name", "Collie Hub") ?: "Collie Hub",
            allowInsecureTls = prefs.getBoolean("allow_insecure_tls", true)
        )
    }

    fun save(cfg: ServerConfig) {
        prefs.edit()
            .putString("primary_url", normalizeUrl(cfg.primaryUrl))
            .putString("lan_url", normalizeUrl(cfg.lanUrl))
            .putString("token", cfg.token.trim())
            .putString("device_name", cfg.deviceName.trim().ifBlank { "Android 手机" })
            .putString("hub_name", cfg.hubName.trim().ifBlank { "Collie Hub" })
            .putBoolean("allow_insecure_tls", cfg.allowInsecureTls)
            .apply()
    }

    fun updateHubName(name: String) {
        if (name.isNotBlank()) {
            prefs.edit().putString("hub_name", name.trim()).apply()
        }
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    companion object {
        fun normalizeUrl(raw: String): String {
            var s = raw.trim().trimEnd('/')
            if (s.isEmpty()) return ""
            if (!s.startsWith("http://") && !s.startsWith("https://")) {
                s = "http://$s"
            }
            return s.trimEnd('/')
        }

        /**
         * Parses any of:
         * 1. QR / pairing link: `https://relay.example/?pair=ABCD1234`
         * 2. Direct master token link: `http://192.168.1.5:7788/?t=abcdef...`
         * 3. CLI command snippet: `collie node --hub http://... --code ABCD1234`
         * 4. Plain base URL: `https://relay.example`
         */
        fun parsePairingInput(raw: String): ParsedPairingInput {
            val text = raw.trim()
            if (text.isEmpty()) return ParsedPairingInput()

            // CLI snippet form
            val hubRegex = Regex("""--hub\s+['"]?([^\s'"]+)['"]?""")
            val codeRegex = Regex("""--code\s+([A-Za-z0-9]+)""")
            val hubMatch = hubRegex.find(text)
            if (hubMatch != null) {
                val url = normalizeUrl(hubMatch.groupValues[1])
                val code = codeRegex.find(text)?.groupValues?.get(1)?.uppercase().orEmpty()
                return ParsedPairingInput(baseUrl = url, pairCode = code)
            }

            // URL inside multiline share text
            val urlRegex = Regex("""https?://[^\s"'<>]+""")
            val candidate = urlRegex.find(text)?.value ?: text
            return try {
                val normalized = normalizeUrl(candidate)
                val uri = Uri.parse(normalized)
                val scheme = uri.scheme ?: "http"
                val authority = uri.encodedAuthority ?: return ParsedPairingInput(baseUrl = normalized)
                val path = (uri.encodedPath ?: "").trimEnd('/')
                val base = "$scheme://$authority$path".trimEnd('/')
                val pairCode = uri.getQueryParameter("pair")?.trim()?.uppercase().orEmpty()
                val directToken = uri.getQueryParameter("t")?.trim().orEmpty()
                ParsedPairingInput(baseUrl = base, pairCode = pairCode, directToken = directToken)
            } catch (_: Exception) {
                ParsedPairingInput(baseUrl = normalizeUrl(text))
            }
        }
    }
}
