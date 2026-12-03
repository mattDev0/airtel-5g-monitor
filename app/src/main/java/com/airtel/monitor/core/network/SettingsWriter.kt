package com.airtel.monitor.core.network

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/**
 * Specification for a single safe settings write:
 * read current object -> validate -> build SET payload -> POST with fresh token -> re-read & verify.
 */
data class WriteSpec<T>(
    val cmd: Int,
    val readCmd: Int = cmd,
    val readExtra: Map<String, Any> = emptyMap(),
    val preflight: (current: JSONObject) -> RouterResult<Unit>? = { null },
    val buildPayload: (current: JSONObject) -> Map<String, Any>,
    val verifyPost: (postJson: JSONObject) -> RouterResult<Unit>? = { null },
    val verify: (readBack: JSONObject) -> Boolean,
    val parseResult: (readBack: JSONObject) -> T,
    val writeTimeoutSeconds: Long = 20L,
    val verifyRetries: Int = 1,
    val verifyDelayMs: Long = 0L,
    val allowEmptyWriteReply: Boolean = false,
    val skipPreRead: Boolean = false,
    val skipVerifyRead: Boolean = false,
    val postAccepted: (postJson: JSONObject) -> Boolean = { false }
)

/**
 * Single write gateway enforcing read-merge-POST-verify without blind POST retries.
 */
class SettingsWriter(
    private val session: RouterSession,
    private val delayFn: suspend (Long) -> Unit = { delay(it) }
) {
    private val writeMutex = Mutex()

    suspend fun <T> write(spec: WriteSpec<T>): RouterResult<T> = writeMutex.withLock {
        val current = if (spec.skipPreRead) {
            JSONObject()
        } else {
            val currentRes = session.execute(spec.readCmd, method = "GET", extra = spec.readExtra)
            when (currentRes) {
                is RouterResult.Ok -> currentRes.data
                is RouterResult.NotLoggedIn -> return@withLock currentRes
                is RouterResult.LimitedAccess -> return@withLock currentRes
                is RouterResult.Unreachable -> return@withLock currentRes
                is RouterResult.BadResponse -> return@withLock currentRes
            }
        }

        when (val preflightResult = spec.preflight(current)) {
            null, is RouterResult.Ok -> Unit
            is RouterResult.NotLoggedIn -> return@withLock preflightResult
            is RouterResult.LimitedAccess -> return@withLock preflightResult
            is RouterResult.Unreachable -> return@withLock preflightResult
            is RouterResult.BadResponse -> return@withLock preflightResult
        }

        val payload = spec.buildPayload(current)
        val postRes = session.executePostWithFreshToken(
            cmd = spec.cmd,
            extra = payload,
            timeoutSeconds = spec.writeTimeoutSeconds,
            allowEmptyReply = spec.allowEmptyWriteReply
        )
        val postJson = when (postRes) {
            is RouterResult.Ok -> postRes.data
            is RouterResult.NotLoggedIn -> return@withLock postRes
            is RouterResult.LimitedAccess -> return@withLock postRes
            is RouterResult.Unreachable -> return@withLock postRes
            is RouterResult.BadResponse -> return@withLock postRes
        }

        if (postJson.length() > 0 || !spec.allowEmptyWriteReply) {
            val msg = postJson.optString("message", "")
            val flag = postJson.optString("flag", "")
            val rejected = !spec.postAccepted(postJson) &&
                !postJson.optBoolean("success", false) &&
                msg != "0" &&
                msg != "success" &&
                flag != "0"
            if (rejected) {
                return@withLock RouterResult.BadResponse(
                    message = msg.ifEmpty { "Router rejected changes for cmd ${spec.cmd}" },
                    rawBody = postJson.toString()
                )
            }
            when (val postFailure = spec.verifyPost(postJson)) {
                null, is RouterResult.Ok -> Unit
                is RouterResult.NotLoggedIn -> return@withLock postFailure
                is RouterResult.LimitedAccess -> return@withLock postFailure
                is RouterResult.Unreachable -> return@withLock postFailure
                is RouterResult.BadResponse -> return@withLock postFailure
            }
        }

        if (spec.skipVerifyRead) {
            return@withLock RouterResult.Ok(spec.parseResult(postJson))
        }

        var lastReadBack: JSONObject? = null
        var lastError: RouterResult<Nothing>? = null
        val checks = spec.verifyRetries.coerceAtLeast(1)

        for (attempt in 0 until checks) {
            if (spec.verifyDelayMs > 0L) {
                delayFn(spec.verifyDelayMs)
            }
            when (val readBackRes = session.execute(spec.readCmd, method = "GET", extra = spec.readExtra)) {
                is RouterResult.Ok -> {
                    lastReadBack = readBackRes.data
                    if (spec.verify(readBackRes.data)) {
                        return@withLock RouterResult.Ok(spec.parseResult(readBackRes.data))
                    }
                }
                is RouterResult.NotLoggedIn -> return@withLock readBackRes
                is RouterResult.LimitedAccess -> return@withLock readBackRes
                is RouterResult.Unreachable -> lastError = readBackRes
                is RouterResult.BadResponse -> lastError = readBackRes
            }
        }

        if (lastReadBack != null) {
            return@withLock RouterResult.BadResponse(
                message = "Router did not confirm the updated settings for cmd ${spec.cmd}",
                rawBody = lastReadBack.toString()
            )
        }
        return@withLock lastError ?: RouterResult.BadResponse(
            message = "Router did not answer verification read for cmd ${spec.cmd}",
            rawBody = postJson.toString()
        )
    }

    /** Commits staged firewall, DHCP IP-MAC, or parental control tables (`cmd 20 APPLY_FILTER`). */
    suspend fun applyFilter(): RouterResult<Unit> = write(
        WriteSpec(
            cmd = 20,
            skipPreRead = true,
            skipVerifyRead = true,
            buildPayload = { emptyMap() },
            verify = { true },
            parseResult = {}
        )
    )
}
