package dev.mattdev0.celldeck.net

data class HttpResponse(
    val statusCode: Int,
    val body: String,
)

interface RouterHttpTransport {
    suspend fun post(
        url: String,
        body: String,
        timeoutMs: Long = 10_000L,
    ): HttpResponse
}

class RouterNetworkException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

class RouterAuthException(
    message: String,
    val lockoutRemainingSeconds: Int = 0,
    val limitedAccess: Boolean = false,
) : Exception(message)
