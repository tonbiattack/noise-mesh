package com.tonbiattack.noisemesh.sync

import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import kotlin.random.Random

/** Server response to POST /api/v1/ingest. */
sealed class IngestOutcome {
    data class Accepted(val acceptedKeys: Set<String>, val thresholds: Thresholds) : IngestOutcome()
    data class Rejected(
        val statusCode: Int,
        val tokenInvalid: Boolean = false,
        val message: String = "",
    ) : IngestOutcome()
    data class Retryable(val reason: String, val retryAfterMs: Long? = null) : IngestOutcome()
}

/** Server response to POST /api/v1/pair. */
sealed class PairOutcome {
    data class Paired(val result: PairResult) : PairOutcome()
    data class Rejected(val statusCode: Int, val message: String) : PairOutcome()
    data class Retryable(val reason: String) : PairOutcome()
}

/**
 * Minimal HTTPS client for pairing and ingest. It uses the platform trust store and never
 * disables certificate or hostname verification. Plain HTTP is only accepted for loopback
 * debug servers (see [TransportGuard]).
 */
class IngestHttpClient(
    private val baseUrl: String,
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 20_000,
) {
    init {
        require(TransportGuard.isAllowedBaseUrl(baseUrl)) {
            "サーバー URL は https:// で始まる必要があります（http:// は localhost デバッグ時のみ）。"
        }
    }

    fun postPair(request: PairRequest): PairOutcome {
        return when (val response = post("/api/v1/pair", null, request.toJson())) {
            is HttpResponse.Success -> try {
                PairOutcome.Paired(parsePairResponse(response.body))
            } catch (e: Exception) {
                PairOutcome.Retryable("応答を解釈できませんでした")
            }
            is HttpResponse.Error -> when {
                response.status == 400 -> PairOutcome.Rejected(
                    response.status,
                    extractError(response.body).ifBlank { "登録コードが無効、期限切れ、または使用済みです。" },
                )
                response.status == 401 || response.status == 403 -> PairOutcome.Rejected(
                    response.status,
                    extractError(response.body).ifBlank { "サーバーに拒否されました。" },
                )
                response.status == 408 || response.status == 425 || response.status == 429 || response.status >= 500 ->
                    PairOutcome.Retryable(extractError(response.body).ifBlank { "HTTP ${response.status}" })
                else -> PairOutcome.Rejected(response.status, extractError(response.body).ifBlank { "HTTP ${response.status}" })
            }
            is HttpResponse.NetworkFailure -> PairOutcome.Retryable(response.reason)
        }
    }

    fun postIngest(token: String, body: org.json.JSONObject): IngestOutcome {
        return when (val response = post("/api/v1/ingest", token, body)) {
            is HttpResponse.Success -> try {
                val result = parseIngestResponse(response.body)
                IngestOutcome.Accepted(result.acceptedKeys, result.thresholds)
            } catch (e: Exception) {
                IngestOutcome.Retryable("応答を解釈できませんでした")
            }
            is HttpResponse.Error -> when {
                response.status == 401 || response.status == 403 -> IngestOutcome.Rejected(
                    statusCode = response.status,
                    tokenInvalid = response.status == 401,
                    message = extractError(response.body).ifBlank { "認証に失敗しました" },
                )
                response.status == 408 || response.status == 425 || response.status == 429 || response.status >= 500 ->
                    IngestOutcome.Retryable(
                        reason = extractError(response.body).ifBlank { "HTTP ${response.status}" },
                        retryAfterMs = response.retryAfterMs,
                    )
                else -> IngestOutcome.Rejected(response.status, message = extractError(response.body).ifBlank { "HTTP ${response.status}" })
            }
            is HttpResponse.NetworkFailure -> IngestOutcome.Retryable(response.reason)
        }
    }

    private sealed class HttpResponse {
        data class Success(val body: String) : HttpResponse()
        data class Error(val status: Int, val body: String, val retryAfterMs: Long?) : HttpResponse()
        data class NetworkFailure(val reason: String) : HttpResponse()
    }

    private fun post(path: String, bearerToken: String?, body: org.json.JSONObject): HttpResponse {
        val payload = body.toString().toByteArray(StandardCharsets.UTF_8)
        return try {
            val connection = (URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                if (bearerToken != null) setRequestProperty("Authorization", "Bearer $bearerToken")
                setFixedLengthStreamingMode(payload.size)
                outputStream.use { it.write(payload) }
            }
            try {
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (status in 200..299) {
                    HttpResponse.Success(text)
                } else {
                    HttpResponse.Error(
                        status = status,
                        body = text,
                        retryAfterMs = connection.getHeaderField("Retry-After")?.trim()?.toLongOrNull()?.let { it * 1000L },
                    )
                }
            } finally {
                connection.disconnect()
            }
        } catch (e: Exception) {
            HttpResponse.NetworkFailure(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun extractError(text: String): String {
        return try {
            val json = org.json.JSONObject(text)
            val detail = json.opt("detail")
            when (detail) {
                is String -> detail
                is org.json.JSONObject -> detail.optString("message")
                else -> json.optJSONObject("error")?.optString("message").orEmpty()
            }
        } catch (_: Exception) {
            ""
        }
    }
}

/** Exponential backoff with full jitter; never sleeps longer than [maxDelayMs]. */
object RetryPolicy {
    const val BASE_DELAY_MS: Long = 2_000
    const val MAX_DELAY_MS: Long = 120_000

    fun delayForAttempt(attempt: Int, random: Random = Random.Default): Long {
        val exponent = attempt.coerceIn(0, 16)
        val cap = minOf(MAX_DELAY_MS, BASE_DELAY_MS shl exponent)
        return random.nextLong(0L, cap + 1L)
    }
}

/** TLS-only transport guard: remote hosts must use https; plain http is allowed only for loopback. */
object TransportGuard {
    fun isAllowedBaseUrl(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase()
        if (lower.startsWith("https://")) return true
        if (!lower.startsWith("http://")) return false
        val hostPort = trimmed.substringAfter("://").substringBefore("/").substringBefore("?").substringBefore("#")
        val host = if (hostPort.startsWith("[")) {
            hostPort.substringBefore("]", missingDelimiterValue = hostPort) + "]"
        } else {
            hostPort.substringBefore(":")
        }.lowercase()
        return host == "localhost" || host == "127.0.0.1" || host == "[::1]"
    }

    fun normalizeBaseUrl(raw: String): String = raw.trim().trimEnd('/')
}
