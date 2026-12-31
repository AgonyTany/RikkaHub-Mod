package me.rerere.mod.runtime

import com.dokar.quickjs.QuickJsInterruptedException
import com.dokar.quickjs.quickJs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive

internal const val MAX_SOURCE = 96 * 1024
internal const val MAX_INPUT = 48 * 1024
internal const val MAX_OUTPUT = 48 * 1024
internal const val MAX_TIME = 5000L

enum class Fault { DENIED, INACTIVE, BUSY, TOO_LARGE, TIMEOUT, SCRIPT, WORKER, SUSPENDED }
sealed interface Outcome {
    data class Success(val json: String) : Outcome
    data class Failure(val reason: Fault) : Outcome
}
internal fun failure(reason: Fault) = Outcome.Failure(reason)

/** Internal transport. Never install host functions or fetch in this VM. Cancellation completes only after execution is drained or further execution is blocked. */
internal fun interface Engine {
    suspend fun run(source: String, input: String, timeout: Long): Outcome
}
internal object QuickEngine : Engine {
    override suspend fun run(source: String, input: String, timeout: Long): Outcome = withContext(Dispatchers.Default) {
        if (source.length > MAX_SOURCE || input.length > MAX_INPUT || timeout !in 1..MAX_TIME) {
            return@withContext failure(Fault.TOO_LARGE)
        }
        try {
            withTimeoutOrNull(timeout) {
                quickJs(Dispatchers.Default) {
                    memoryLimit = 32L * 1024 * 1024
                    maxStackSize = 256L * 1024
                    evaluationTimeoutMillis = timeout
                    // Capture intrinsics before running plugin code, and serialize in the timed VM.
                    val result = evaluate<String>("""
                        (() => {
                            'use strict';
                            const stringify = JSON.stringify;
                            const input = JSON.parse(${JsonPrimitive(input)});
                            const handler = (0,eval)(${JsonPrimitive("(\n$source\n)")});
                            if (typeof handler !== 'function') throw Error('entry');
                            const value = handler(input);
                            if (value != null && typeof value.then === 'function') throw Error('sync only');
                            const text = stringify(value);
                            if (typeof text !== 'string') throw Error('not JSON');
                            return text.length > $MAX_OUTPUT ? '' : text;
                        })()
                    """.trimIndent())
                    if (result.isEmpty() || result.length > MAX_OUTPUT) failure(Fault.TOO_LARGE)
                    else Outcome.Success(result)
                }
            } ?: failure(Fault.TIMEOUT)
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: QuickJsInterruptedException) { failure(Fault.TIMEOUT) }
        catch (_: Exception) { failure(Fault.SCRIPT) }
    }
}
