package com.mobiinfer.demo.market

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * HTTPS transport for market index and probe requests. Redirects are followed
 * (HuggingFace file downloads redirect to its CDN), bodies are capped so a
 * hostile or misbehaving server cannot exhaust memory.
 */
class UrlConnectionMarketHttp(
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 15_000,
    private val maxBodyBytes: Int = 2 * 1024 * 1024,
) : MarketHttpTransport {
    override suspend fun request(url: String, headers: Map<String, String>): MarketHttpResponse =
        withContext(Dispatchers.IO) {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("User-Agent", "MobiInfer-Market/1.0")
                setRequestProperty("Accept", "application/json, application/octet-stream;q=0.9, */*;q=0.5")
                for ((key, value) in headers) setRequestProperty(key, value)
            }
            try {
                val code = connection.responseCode
                if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                    return@withContext MarketHttpResponse(code, etag = connection.getHeaderField("ETag"))
                }
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    var total = 0
                    while (total < maxBodyBytes) {
                        val read = input.read(buffer, 0, minOf(buffer.size, maxBodyBytes - total))
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        total += read
                    }
                    out.toByteArray()
                } ?: ByteArray(0)
                MarketHttpResponse(code, body, connection.getHeaderField("ETag"))
            } finally {
                connection.disconnect()
            }
        }
}
