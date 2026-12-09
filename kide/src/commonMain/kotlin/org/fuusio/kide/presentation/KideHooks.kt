/* Kide
 *
 * Copyright 2025 - 2026 Marko Salmela.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.fuusio.kide.presentation

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import org.fuusio.kide.log.KideLog

/**
 * Marker interface for a processor that opts out of global lifecycle hooks registered with
 * [KideHooks] (and `UseCaseHooks` in `kide-clean-architecture`).
 *
 * Implement this on processors that should never be auto-instrumented — even in debug builds —
 * for example, screens handling credentials or PINs whose state must not be recorded in traces,
 * or high-frequency processors (gestures, animations) that would flood a shared trace buffer.
 *
 * Using a marker interface rather than an overridable property avoids reading an uninitialized
 * subclass field from [PresentationProcessor]'s `init` block and requires no reflection across
 * Kotlin Multiplatform targets.
 *
 * Explicit interceptors passed directly to a processor's constructor are unaffected.
 */
public interface ExcludeFromHooks

/**
 * A process-level hook notified whenever a [PresentationProcessor] is constructed or closed.
 *
 * Hooks allow cross-cutting tooling (such as `kide-devtools`'s `KideDebug.install()`) to
 * attach interceptors and observe processor lifecycles automatically without threading
 * debug-only boilerplate through every processor constructor and DI factory.
 *
 * Implementations must be thread-safe and fast: [onCreated] runs synchronously during
 * [PresentationProcessor] construction (before subclass `init` blocks finish, so hooks must
 * not read subclass-specific properties) and [onClosed] runs from [PresentationProcessor.close].
 */
public interface ProcessorLifecycleHook {

    /**
     * Invoked during [processor] construction, before its intent loop begins processing.
     *
     * @return Zero or more [KideInterceptor]s to append to the processor's own interceptors.
     */
    public fun <I : ViewIntent, S : ViewState, E : SideEffect> onCreated(
        processor: PresentationProcessor<I, S, E>,
    ): List<KideInterceptor<I, S, E>> = emptyList()

    /**
     * Invoked once from [PresentationProcessor.close], after the processor has been marked
     * closed and its resources have been torn down.
     */
    public fun onClosed(processor: PresentationProcessor<*, *, *>) {}
}

/**
 * Process-level registry of [ProcessorLifecycleHook]s consulted by every [PresentationProcessor]
 * on construction and [close][PresentationProcessor.close].
 *
 * When no hooks are registered (the default in release builds), the cost is a single atomic
 * load returning an empty list. Processors implementing [ExcludeFromHooks] bypass all
 * registered hooks.
 *
 * Failures thrown by a hook are caught and logged so that a misbehaving debug or telemetry
 * hook can never break processor construction or teardown.
 */
@OptIn(ExperimentalAtomicApi::class)
public object KideHooks {

    private const val TAG = "KideHooks"

    private val hooksRef = AtomicReference<List<ProcessorLifecycleHook>>(emptyList())

    /**
     * `true` when no [ProcessorLifecycleHook]s are currently registered.
     */
    public val isEmpty: Boolean
        get() = hooksRef.load().isEmpty()

    /**
     * Registers [hook] to be notified of future [PresentationProcessor] creations and closures.
     * Idempotent: registering the same hook instance more than once is a no-op.
     */
    public fun register(hook: ProcessorLifecycleHook) {
        update { current ->
            if (current.any { it === hook }) current else current + hook
        }
    }

    /**
     * Unregisters [hook]. No-op if [hook] is not currently registered.
     */
    public fun unregister(hook: ProcessorLifecycleHook) {
        update { current ->
            if (current.none { it === hook }) current else current.filterNot { it === hook }
        }
    }

    /**
     * Removes all registered hooks. Intended for test isolation and teardown.
     */
    public fun clear() {
        hooksRef.store(emptyList())
    }

    internal fun <I : ViewIntent, S : ViewState, E : SideEffect> notifyCreated(
        processor: PresentationProcessor<I, S, E>,
    ): List<KideInterceptor<I, S, E>> {
        if (processor is ExcludeFromHooks) return emptyList()
        val hooks = hooksRef.load()
        if (hooks.isEmpty()) return emptyList()
        val result = mutableListOf<KideInterceptor<I, S, E>>()
        for (hook in hooks) {
            try {
                result.addAll(hook.onCreated(processor))
            } catch (throwable: Throwable) {
                KideLog.w(TAG, throwable) {
                    "ProcessorLifecycleHook.onCreated failed for ${processor::class.simpleName}"
                }
            }
        }
        return result
    }

    internal fun notifyClosed(processor: PresentationProcessor<*, *, *>) {
        if (processor is ExcludeFromHooks) return
        val hooks = hooksRef.load()
        if (hooks.isEmpty()) return
        for (hook in hooks) {
            try {
                hook.onClosed(processor)
            } catch (throwable: Throwable) {
                KideLog.w(TAG, throwable) {
                    "ProcessorLifecycleHook.onClosed failed for ${processor::class.simpleName}"
                }
            }
        }
    }

    private fun update(transform: (List<ProcessorLifecycleHook>) -> List<ProcessorLifecycleHook>) {
        while (true) {
            val current = hooksRef.load()
            val next = transform(current)
            if (next === current || hooksRef.compareAndSet(current, next)) return
        }
    }
}
