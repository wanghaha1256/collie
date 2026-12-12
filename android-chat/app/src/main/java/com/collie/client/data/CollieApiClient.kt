package com.collie.client.data

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.coroutineContext

class RelayHubSleepingException(message: String) : IOException(message)
class UnauthorizedTokenException(message: String) : IOException(message)

class CollieApiClient(val json: Json) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    @Volatile
    private var cachedInsecureFlag: Boolean? = null

    @Volatile
    private var restClient: OkHttpClient = buildHttpClient(allowInsecure = true, sse = false)

    @Volatile
    private var sseClient: OkHttpClient = buildHttpClient(allowInsecure = true, sse = true)

    @Volatile
    private var lanProbeClient: OkHttpClient = buildHttpClient(allowInsecure = true, sse = false, fastProbe = true)

    @Volatile
    var activeEndpointIsLan: Boolean = false
        private set

    @Volatile
    private var lastEndpointCheckMs: Long = 0L

    fun ensureClients(allowInsecure: Boolean) {
        if (cachedInsecureFlag == allowInsecure) return
        cachedInsecureFlag = allowInsecure
        restClient = buildHttpClient(allowInsecure, sse = false)
        sseClient = buildHttpClient(allowInsecure, sse = true)
        lanProbeClient = buildHttpClient(allowInsecure, sse = false, fastProbe = true)
    }

    fun buildImageClient(cfg: ServerConfig): OkHttpClient {
        ensureClients(cfg.allowInsecureTls)
        return restClient.newBuilder()
            .addInterceptor { chain ->
                val req = chain.request().newBuilder()
                    .header("Authorization", "Bearer ${cfg.token}")
                    .build()
                chain.proceed(req)
            }
            .build()
    }

    suspend fun resolveActiveBaseUrl(cfg: ServerConfig, forceCheck: Boolean = false): String =
        withContext(Dispatchers.IO) {
            ensureClients(cfg.allowInsecureTls)
            val lan = ServerPrefs.normalizeUrl(cfg.lanUrl)
            val primary = ServerPrefs.normalizeUrl(cfg.primaryUrl)
            if (lan.isBlank() || lan == primary) {
                activeEndpointIsLan = false
                return@withContext primary
            }
            val now = System.currentTimeMillis()
            if (!forceCheck && now - lastEndpointCheckMs < 20_000L) {
                return@withContext if (activeEndpointIsLan) lan else primary
            }
            lastEndpointCheckMs = now
            val lanReachable = runCatching {
                val req = Request.Builder()
                    .url("$lan/api/version")
                    .header("Authorization", "Bearer ${cfg.token}")
                    .get()
                    .build()
                lanProbeClient.newCall(req).execute().use { it.isSuccessful }
            }.getOrDefault(false)
            activeEndpointIsLan = lanReachable
            if (lanReachable) lan else primary
        }

    suspend fun pairDevice(
        baseUrl: String,
        code: String,
        deviceName: String,
        allowInsecureTls: Boolean
    ): Pair<String, String> = withContext(Dispatchers.IO) {
        ensureClients(allowInsecureTls)
        val normUrl = ServerPrefs.normalizeUrl(baseUrl)
        val bodyObj = buildJsonObject {
            put("code", code.trim().uppercase())
            put("kind", "browser")
            put("name", deviceName.ifBlank { "Android 手机" })
            put("os", "Android ${android.os.Build.VERSION.RELEASE}")
            put("want_token", true)
        }
        val req = Request.Builder()
            .url("$normUrl/api/pair")
            .post(bodyObj.toString().toRequestBody(jsonMedia))
            .build()
        restClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            if (resp.code == 503 && obj?.get("relay_offline")?.jsonPrimitive?.booleanOrNull == true) {
                throw RelayHubSleepingException(
                    obj["error"]?.jsonPrimitive?.content ?: "跳板机在线，但本地电脑当前离线，请先唤醒本地电脑完成首次配对"
                )
            }
            if (!resp.isSuccessful) {
                val msg = obj?.get("error")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                    ?: "配对失败（HTTP ${resp.code}）"
                throw IOException(msg)
            }
            val token = obj?.get("token")?.jsonPrimitive?.content.orEmpty()
            val id = obj?.get("id")?.jsonPrimitive?.content.orEmpty()
            if (token.isBlank()) throw IOException("服务端未返回有效访问令牌")
            id to token
        }
    }

    suspend fun fetchExternalSessions(cfg: ServerConfig): List<ExternalSession> = withContext(Dispatchers.IO) {
        val raw = executeAuthedGet(resolveActiveBaseUrl(cfg), "/api/external", cfg.token)
        json.decodeFromString<ExternalSessionsResponse>(raw).sessions
    }

    suspend fun fetchHistorySessions(cfg: ServerConfig): List<HistorySession> = withContext(Dispatchers.IO) {
        val raw = executeAuthedGet(resolveActiveBaseUrl(cfg), "/api/history", cfg.token)
        json.decodeFromString<HistorySessionsResponse>(raw).sessions
    }

    suspend fun fetchRecentTranscript(cfg: ServerConfig, item: RecentSession, before: Long = 0): SessionTranscript =
        withContext(Dispatchers.IO) {
            val base = resolveActiveBaseUrl(cfg)
            // Build a relative API path; executeAuthedGet preserves any configured base prefix.
            val url = "http://localhost/".toHttpUrl().newBuilder()
            if (item.historical) {
                url.addPathSegments("api/transcript")
                    .addQueryParameter("kind", item.kind)
                    .addQueryParameter("session", item.session)
                    .addQueryParameter("cwd", item.cwd)
                if (item.machine.isNotBlank()) url.addQueryParameter("machine", item.machine)
            } else {
                url.addPathSegments("api/external").addPathSegment(item.id)
                    .addPathSegment(if (before > 0) "earlier" else "snapshot")
            }
            if (before > 0) url.addQueryParameter("before", before.toString())
            val built = url.build()
            val path = built.encodedPath + (built.encodedQuery?.let { "?$it" } ?: "")
            val raw = executeAuthedGet(base, path, cfg.token)
            if (!item.historical && before == 0L) {
                val patch = json.decodeFromString<ExternalTranscriptSnapshot>(raw)
                SessionTranscript(patch.msgs, patch.earlier)
            } else json.decodeFromString<SessionTranscript>(raw)
        }

    suspend fun fetchBootstrap(cfg: ServerConfig, forceEndpointProbe: Boolean = false): MobileBootstrapResponse =
        withContext(Dispatchers.IO) {
            val base = resolveActiveBaseUrl(cfg, forceEndpointProbe)
            val raw = executeAuthedGet(base, "/api/mobile/bootstrap", cfg.token)
            json.decodeFromString<MobileBootstrapResponse>(raw)
        }

    suspend fun fetchDeltaSync(cfg: ServerConfig, afterSeq: Long, thread: String = "chat:main"): MobileSyncResponse =
        withContext(Dispatchers.IO) {
            val base = resolveActiveBaseUrl(cfg)
            val qThread = Uri.encode(thread.ifBlank { "chat:main" })
            val raw = executeAuthedGet(base, "/api/mobile/sync?after_n=$afterSeq&thread=$qThread", cfg.token)
            json.decodeFromString<MobileSyncResponse>(raw)
        }

    suspend fun fetchEarlier(cfg: ServerConfig, beforeEntryId: String): EarlierResponse =
        withContext(Dispatchers.IO) {
            val base = resolveActiveBaseUrl(cfg)
            val raw = executeAuthedGet(base, "/api/super/earlier?before=${Uri.encode(beforeEntryId)}", cfg.token)
            json.decodeFromString<EarlierResponse>(raw)
        }

    suspend fun fetchThreads(cfg: ServerConfig): List<MobileThreadItem> =
        withContext(Dispatchers.IO) {
            val base = resolveActiveBaseUrl(cfg)
            val raw = executeAuthedGet(base, "/api/mobile/threads", cfg.token)
            val obj = json.parseToJsonElement(raw).jsonObject
            val arr = obj["threads"] ?: return@withContext emptyList()
            json.decodeFromString<List<MobileThreadItem>>(arr.toString())
        }

    suspend fun fetchThreadDetail(cfg: ServerConfig, threadId: String): MobileThreadDetailResponse =
        withContext(Dispatchers.IO) {
            val base = resolveActiveBaseUrl(cfg)
            val raw = executeAuthedGet(base, "/api/mobile/thread?id=${Uri.encode(threadId)}", cfg.token)
            json.decodeFromString<MobileThreadDetailResponse>(raw)
        }

    suspend fun uploadFile(cfg: ServerConfig, fileName: String, localFile: File, mimeType: String): String =
        withContext(Dispatchers.IO) {
            val base = resolveActiveBaseUrl(cfg)
            val media = (mimeType.ifBlank { "application/octet-stream" }).toMediaType()
            val req = Request.Builder()
                .url("$base/api/uploads?name=${Uri.encode(fileName)}")
                .header("Authorization", "Bearer ${cfg.token}")
                .post(okhttp3.RequestBody.create(media, localFile))
                .build()
            restClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                checkHttpErrors(resp.code, raw)
                val obj = json.parseToJsonElement(raw).jsonObject
                obj["path"]?.jsonPrimitive?.content ?: throw IOException("上传未返回路径")
            }
        }

    suspend fun sendSay(
        cfg: ServerConfig,
        text: String,
        clientMsgId: String,
        reEntryId: String = "",
        isPick: Boolean = false,
        machine: String = "",
        kind: String = "",
        model: String = "",
        effort: String = ""
    ): String = withContext(Dispatchers.IO) {
        val base = resolveActiveBaseUrl(cfg)
        val payload = buildJsonObject {
            put("text", text)
            put("client_msg_id", clientMsgId)
            if (reEntryId.isNotBlank()) put("re", reEntryId)
            if (isPick) put("pick", true)
            if (machine.isNotBlank()) put("machine", machine)
            if (kind.isNotBlank()) put("kind", kind)
            if (model.isNotBlank()) put("model", model)
            if (effort.isNotBlank()) put("effort", effort)
        }
        val raw = executeAuthedPost(base, "/api/super/say", cfg.token, payload)
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
        obj?.get("entry")?.jsonPrimitive?.content.orEmpty()
    }

    suspend fun markRead(cfg: ServerConfig, entryId: String) = withContext(Dispatchers.IO) {
        if (entryId.isBlank()) return@withContext
        val base = resolveActiveBaseUrl(cfg)
        executeAuthedPost(base, "/api/chat/read", cfg.token, buildJsonObject {
            put("entry_id", entryId)
        })
    }

    suspend fun togglePin(cfg: ServerConfig, entryId: String, pinned: Boolean) = withContext(Dispatchers.IO) {
        val base = resolveActiveBaseUrl(cfg)
        executeAuthedPost(base, "/api/super/pin", cfg.token, buildJsonObject {
            put("id", entryId)
            put("pinned", pinned)
        })
    }

    suspend fun clapEntry(cfg: ServerConfig, entryId: String, delta: Int = 1) = withContext(Dispatchers.IO) {
        val base = resolveActiveBaseUrl(cfg)
        executeAuthedPost(base, "/api/chat/clap", cfg.token, buildJsonObject {
            put("entry_id", entryId)
            put("delta", delta)
        })
    }

    suspend fun dismissEntry(cfg: ServerConfig, entryId: String) = withContext(Dispatchers.IO) {
        val base = resolveActiveBaseUrl(cfg)
        executeAuthedPost(base, "/api/super/dismiss", cfg.token, buildJsonObject {
            put("id", entryId)
        })
    }

    suspend fun reportSeen(cfg: ServerConfig) = withContext(Dispatchers.IO) {
        val base = resolveActiveBaseUrl(cfg)
        executeAuthedPost(base, "/api/super/seen", cfg.token, buildJsonObject {
            put("url", base)
            put("client", "android")
        })
    }

    suspend fun stopWorker(cfg: ServerConfig, workerName: String) = withContext(Dispatchers.IO) {
        val base = resolveActiveBaseUrl(cfg)
        executeAuthedPost(base, "/api/super/stop", cfg.token, buildJsonObject {
            put("worker", workerName)
        })
    }

    suspend fun fetchPaneSnapshot(cfg: ServerConfig, paneId: String): MobilePaneSnapshot =
        withContext(Dispatchers.IO) {
            val base = resolveActiveBaseUrl(cfg)
            val raw = executeAuthedGet(base, "/api/mobile/panes/${Uri.encode(paneId)}/snapshot", cfg.token)
            json.decodeFromString<MobilePaneSnapshot>(raw)
        }

    suspend fun answerPaneDialog(cfg: ServerConfig, paneId: String, choiceIndex: Int?, choiceText: String = "") =
        withContext(Dispatchers.IO) {
            val base = resolveActiveBaseUrl(cfg)
            val body = buildJsonObject {
                if (choiceIndex != null) put("choice_index", choiceIndex)
                if (choiceText.isNotBlank()) put("choice", choiceText)
            }
            executeAuthedPost(base, "/api/mobile/panes/${Uri.encode(paneId)}/answer", cfg.token, body)
        }

    suspend fun sendPaneKeys(cfg: ServerConfig, paneId: String, keys: List<String>) =
        withContext(Dispatchers.IO) {
            val base = resolveActiveBaseUrl(cfg)
            val arr = JsonArray(keys.map { JsonPrimitive(it) })
            val body = JsonObject(mapOf("keys" to arr))
            executeAuthedPost(base, "/api/panes/${Uri.encode(paneId)}/keys", cfg.token, body)
        }

    suspend fun sendPaneText(cfg: ServerConfig, paneId: String, text: String, enter: Boolean = true) =
        withContext(Dispatchers.IO) {
            val base = resolveActiveBaseUrl(cfg)
            executeAuthedPost(base, "/api/panes/${Uri.encode(paneId)}/text", cfg.token, buildJsonObject {
                put("text", text)
                put("enter", enter)
            })
        }

    suspend fun promptAgent(cfg: ServerConfig, target: String, text: String) =
        withContext(Dispatchers.IO) {
            val base = resolveActiveBaseUrl(cfg)
            executeAuthedPost(base, "/api/agents/${Uri.encode(target)}/prompt", cfg.token, buildJsonObject {
                put("text", text)
            })
        }

    fun filePreviewUrl(cfg: ServerConfig, remotePath: String): String {
        val base = if (activeEndpointIsLan && cfg.lanUrl.isNotBlank()) {
            ServerPrefs.normalizeUrl(cfg.lanUrl)
        } else {
            ServerPrefs.normalizeUrl(cfg.primaryUrl)
        }
        // The Hub returns image bytes only when explicitly requested, even for image paths.
        return "$base/api/file".toHttpUrl().newBuilder()
            .addQueryParameter("path", remotePath)
            .apply { if (isPreviewImagePath(remotePath)) addQueryParameter("as", "image") }
            .build().toString()
    }

    suspend fun streamEvents(
        cfg: ServerConfig,
        onConnected: (isLan: Boolean) -> Unit,
        onSuperEvent: (SuperView) -> Unit,
        onStateEvent: (PaneState) -> Unit
    ) = withContext(Dispatchers.IO) {
        val base = resolveActiveBaseUrl(cfg, forceCheck = true)
        val req = Request.Builder()
            .url("$base/api/events")
            .header("X-Collie-Client", "android-chat")
            .header("Authorization", "Bearer ${cfg.token}")
            .header("Accept", "text/event-stream")
            .header("Cache-Control", "no-cache")
            .get()
            .build()

        sseClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val raw = resp.body?.string().orEmpty()
                checkHttpErrors(resp.code, raw)
                throw IOException("SSE HTTP ${resp.code}")
            }
            onConnected(activeEndpointIsLan)
            val source = resp.body?.source() ?: throw IOException("Empty SSE stream")
            var eventType = ""
            val dataBuf = StringBuilder()

            while (coroutineContext.isActive) {
                val line = source.readUtf8Line() ?: break
                when {
                    line.startsWith(":") -> Unit // keepalive comment
                    line.startsWith("event:") -> {
                        eventType = line.removePrefix("event:").trim()
                    }
                    line.startsWith("data:") -> {
                        if (dataBuf.isNotEmpty()) dataBuf.append('\n')
                        dataBuf.append(line.removePrefix("data:").trimStart())
                    }
                    line.isEmpty() -> {
                        if (dataBuf.isNotEmpty()) {
                            val payload = dataBuf.toString()
                            dataBuf.clear()
                            when (eventType) {
                                "super" -> runCatching {
                                    json.decodeFromString<SuperView>(payload)
                                }.getOrNull()?.let(onSuperEvent)
                                "state" -> runCatching {
                                    json.decodeFromString<PaneState>(payload)
                                }.getOrNull()?.let(onStateEvent)
                            }
                        }
                        eventType = ""
                    }
                }
            }
        }
    }

    private fun executeAuthedGet(baseUrl: String, path: String, token: String): String {
        val req = Request.Builder()
            .url("$baseUrl$path")
            .header("Authorization", "Bearer $token")
            .header("X-Collie-Client", "android-chat")
            .get()
            .build()
        restClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            checkHttpErrors(resp.code, raw)
            return raw
        }
    }

    private fun executeAuthedPost(baseUrl: String, path: String, token: String, payload: JsonObject): String {
        val req = Request.Builder()
            .url("$baseUrl$path")
            .header("Authorization", "Bearer $token")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        restClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            checkHttpErrors(resp.code, raw)
            return raw
        }
    }

    private fun checkHttpErrors(code: Int, rawBody: String) {
        if (code in 200..299) return
        val obj = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
        val msg = obj?.get("error")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        if (code == 401) {
            throw UnauthorizedTokenException(msg ?: "设备令牌已失效或被移除，请重新配对")
        }
        if (code == 503 && obj?.get("relay_offline")?.jsonPrimitive?.booleanOrNull == true) {
            throw RelayHubSleepingException(msg ?: "本地主力电脑当前离线或休眠中")
        }
        throw IOException(msg ?: "请求失败 (HTTP $code)")
    }

    private fun buildHttpClient(
        allowInsecure: Boolean,
        sse: Boolean,
        fastProbe: Boolean = false
    ): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(if (fastProbe) 650 else 8_000, TimeUnit.MILLISECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .readTimeout(
                when {
                    sse -> 0L
                    fastProbe -> 800L
                    else -> 25_000L
                },
                TimeUnit.MILLISECONDS
            )
            .retryOnConnectionFailure(!fastProbe)

        if (allowInsecure) {
            val trustAll = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, arrayOf<TrustManager>(trustAll), SecureRandom())
            builder.sslSocketFactory(sslContext.socketFactory, trustAll)
            builder.hostnameVerifier { _, _ -> true }
        }
        return builder.build()
    }
}

/** Shared by URL generation and attachment rendering so their supported formats cannot drift. */
fun isPreviewImagePath(path: String): Boolean =
    path.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT) in setOf("png", "jpg", "jpeg", "webp", "gif")
