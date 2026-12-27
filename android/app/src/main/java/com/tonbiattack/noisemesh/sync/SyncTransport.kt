package com.tonbiattack.noisemesh.sync

import org.json.JSONObject

/** Transport used by pairing and ingest logic; injectable so retry logic can be tested offline. */
interface PairTransport {
    fun postPair(baseUrl: String, request: PairRequest): PairOutcome
}

interface IngestTransport {
    fun postIngest(baseUrl: String, token: String, body: JSONObject): IngestOutcome
}

/** Both transports used by [SyncManager]; a single type keeps Kotlin type inference simple. */
interface SyncTransport : PairTransport, IngestTransport

/** Real HTTP transport backed by [IngestHttpClient] (platform TLS verification, no bypass). */
object HttpTransport : SyncTransport {
    override fun postPair(baseUrl: String, request: PairRequest): PairOutcome {
        if (!TransportGuard.isAllowedBaseUrl(baseUrl)) {
            return PairOutcome.Rejected(0, "サーバー URL は https:// で始まる必要があります（http:// は localhost デバッグ時のみ）。")
        }
        return IngestHttpClient(baseUrl).postPair(request)
    }

    override fun postIngest(baseUrl: String, token: String, body: JSONObject): IngestOutcome {
        if (!TransportGuard.isAllowedBaseUrl(baseUrl)) {
            return IngestOutcome.Rejected(0, message = "サーバー URL は https:// で始まる必要があります（http:// は localhost デバッグ時のみ）。")
        }
        return IngestHttpClient(baseUrl).postIngest(token, body)
    }
}
