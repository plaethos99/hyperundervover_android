package com.hearopilot.app.domain.assist

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** One speech-to-text service. */
fun interface SttBackend {
    suspend fun transcribe(wav: ByteArray): String
}

/**
 * One backend that tries each of [backends] in turn, or null when there are none. All but the
 * last get [eachTimeoutMillis]. If none works, the first one's error is reported.
 */
fun firstWorking(backends: List<SttBackend>, eachTimeoutMillis: Long = 8_000): SttBackend? {
    if (backends.size < 2) return backends.firstOrNull()
    return SttBackend { wav ->
        var firstError: Exception? = null
        for ((index, backend) in backends.withIndex()) {
            try {
                return@SttBackend if (index == backends.lastIndex) backend.transcribe(wav)
                else withTimeout(eachTimeoutMillis) { backend.transcribe(wav) }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                firstError = firstError ?: SttException("Timed out", retryable = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                firstError = firstError ?: e
            }
        }
        throw firstError!!
    }
}

/**
 * A failed transcription request.
 *
 * @property retryable False for errors that will not go away by themselves (bad key, bad request)
 */
class SttException(
    message: String,
    val retryable: Boolean,
    val retryAfterSeconds: Double? = null
) : Exception(message)

/**
 * The chosen service (Groq or Cartesia) first, the others as the backup, by the rules in ANDROID_PLAN.md:
 * - no key for one of them: use the other
 * - 429, 5xx, network error or timeout: send the same audio to the backup right away
 * - 429: stay on the backup until retry-after ends
 * - 3 failures in a row: stay on the backup for 60 s, then try the primary again
 * - urgent audio (Answer pressed): if the primary is slow, also ask the backup, first reply wins
 *
 * A bad key or bad request is reported, not hidden behind the backup.
 */
class FailoverTranscriber(
    private val primary: suspend () -> SttBackend?,
    private val backup: suspend () -> SttBackend?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val primaryTimeoutMillis: Long = 4_000,
    private val hedgeAfterMillis: Long = 1_500,
    private val soloTimeoutMillis: Long = 30_000,
    private val onBackupUsed: (Boolean) -> Unit = {}
) {
    private var failures = 0
    private var skipPrimaryUntil = 0L

    suspend fun transcribe(wav: ByteArray, urgent: Boolean = false): String {
        val main = primary()
        val spare = backup()
        return when {
            main == null && spare == null -> throw SttException("No speech service is set up. Add a Groq or Cartesia key in Settings.", retryable = false)
            spare == null -> withTimeout(soloTimeoutMillis) { main!!.transcribe(wav) }.also { onBackupUsed(false) }
            main == null -> withTimeout(soloTimeoutMillis) { spare.transcribe(wav) }.also { onBackupUsed(true) }
            clock() < skipPrimaryUntil -> withTimeout(soloTimeoutMillis) { spare.transcribe(wav) }.also { onBackupUsed(true) }
            urgent -> hedged(wav, main, spare)
            else -> sequential(wav, main, spare)
        }
    }

    private suspend fun sequential(wav: ByteArray, main: SttBackend, spare: SttBackend): String {
        val result = attempt { withTimeout(primaryTimeoutMillis) { main.transcribe(wav) } }
        result.onSuccess { recordSuccess(); onBackupUsed(false); return it }
        recordFailure(result.exceptionOrNull())
        return withTimeout(soloTimeoutMillis) { spare.transcribe(wav) }.also { onBackupUsed(true) }
    }

    private suspend fun hedged(wav: ByteArray, main: SttBackend, spare: SttBackend): String = coroutineScope {
        val fromMain = async { attempt { withTimeout(soloTimeoutMillis) { main.transcribe(wav) } } }
        val early = withTimeoutOrNull(hedgeAfterMillis) { fromMain.await() }
        if (early != null) {
            early.onSuccess { recordSuccess(); onBackupUsed(false); return@coroutineScope it }
            recordFailure(early.exceptionOrNull())
            return@coroutineScope withTimeout(soloTimeoutMillis) { spare.transcribe(wav) }.also { onBackupUsed(true) }
        }
        val fromSpare = async { attempt { withTimeout(soloTimeoutMillis) { spare.transcribe(wav) } } }
        val (first, firstIsMain) = select<Pair<Result<String>, Boolean>> {
            fromMain.onAwait { it to true }
            fromSpare.onAwait { it to false }
        }
        first.getOrNull()?.let { text ->
            (if (firstIsMain) fromSpare else fromMain).cancel()
            if (firstIsMain) recordSuccess()
            onBackupUsed(!firstIsMain)
            return@coroutineScope text
        }
        if (firstIsMain) recordFailure(first.exceptionOrNull())
        val second = (if (firstIsMain) fromSpare else fromMain).await()
        second.onSuccess { onBackupUsed(firstIsMain) }
        second.getOrThrow()
    }

    /** Runs a request. Cancelling the caller still cancels; a timeout is an ordinary failure. */
    private suspend fun attempt(block: suspend () -> String): Result<String> = try {
        Result.success(block())
    } catch (e: TimeoutCancellationException) {
        Result.failure(SttException("Timed out", retryable = true))
    } catch (e: CancellationException) {
        throw e
    } catch (e: SttException) {
        if (!e.retryable) throw e
        Result.failure(e)
    } catch (e: Exception) {
        Result.failure(e)
    }

    private fun recordSuccess() {
        failures = 0
    }

    private fun recordFailure(error: Throwable?) {
        failures++
        val retryAfter = (error as? SttException)?.retryAfterSeconds
        when {
            retryAfter != null -> skipPrimaryUntil = clock() + (retryAfter * 1000).toLong()
            failures >= FAILURES_BEFORE_BREAK -> skipPrimaryUntil = clock() + BREAK_MILLIS
        }
        if (failures >= FAILURES_BEFORE_BREAK) failures = 0
    }

    companion object {
        private const val FAILURES_BEFORE_BREAK = 3
        private const val BREAK_MILLIS = 60_000L
    }
}
