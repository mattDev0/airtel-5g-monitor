package dev.mattdev0.celldeck.platform

import android.net.Network
import dev.mattdev0.celldeck.net.HttpResponse
import dev.mattdev0.celldeck.net.RouterHttpTransport
import dev.mattdev0.celldeck.net.RouterNetworkException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory

class OkHttpRouterTransport : RouterHttpTransport {
    private val wifiNetworkRef = AtomicReference<Network?>(null)

    private val baseClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    fun setWifiNetwork(network: Network?) {
        wifiNetworkRef.set(network)
    }

    override suspend fun post(url: String, body: String, timeoutMs: Long): HttpResponse =
        withContext(Dispatchers.IO) {
            val network = wifiNetworkRef.get()
            val client = baseClient.newBuilder()
                .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .socketFactory(network?.socketFactory ?: SocketFactory.getDefault())
                .build()

            val request = Request.Builder()
                .url(url)
                .post(body.toRequestBody(JSON_MEDIA_TYPE))
                .header("Content-Type", "application/json")
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    val respBody = response.body?.string().orEmpty()
                    HttpResponse(statusCode = response.code, body = respBody)
                }
            } catch (e: IOException) {
                throw RouterNetworkException(e.message ?: "Network error connecting to router", e)
            }
        }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
