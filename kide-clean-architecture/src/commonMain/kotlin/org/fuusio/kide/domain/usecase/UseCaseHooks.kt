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

package org.fuusio.kide.domain.usecase

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import org.fuusio.kide.domain.entity.State
import org.fuusio.kide.log.KideLog
import org.fuusio.kide.presentation.ExcludeFromHooks

/**
 * A process-level hook notified whenever an [AbstractUseCaseProcessor] is constructed.
 *
 * Hooks allow cross-cutting tooling (such as `kide-clean-architecture-devtools`'s
 * `UseCaseDebug.install()`) to attach [UseCaseInterceptor]s automatically without threading
 * debug-only boilerplate through every use-case processor constructor and DI module.
 *
 * Implementations must be thread-safe and fast: [onCreated] runs synchronously during
 * [AbstractUseCaseProcessor] construction (before subclass `init` blocks finish, so hooks must
 * not read subclass-specific properties).
 */
public interface UseCaseLifecycleHook {

    /**
     * Invoked during [processor] construction.
     *
     * @return Zero or more [UseCaseInterceptor]s to append to the processor's own interceptors.
     */
    public fun <S : State, I : UseCaseIntent<S>> onCreated(
        processor: UseCaseProcessor<S, I>,
    ): List<UseCaseInterceptor<S, I>> = emptyList()
}

/**
 * Process-level registry of [UseCaseLifecycleHook]s consulted by every [AbstractUseCaseProcessor]
 * on construction.
 *
 * When no hooks are registered (the default in release builds), the cost is a single atomic
 * load returning an empty list. Processors implementing [ExcludeFromHooks] bypass all
 * registered hooks.
 *
 * Failures thrown by a hook are caught and logged so that a misbehaving debug or telemetry
 * hook can never break use-case processor construction.
 */
@OptIn(ExperimentalAtomicApi::class)
public object UseCaseHooks {

    private const val TAG = "UseCaseHooks"

    private val hooksRef = AtomicReference<List<UseCaseLifecycleHook>>(emptyList())

    /**
     * `true` when no [UseCaseLifecycleHook]s are currently registered.
     */
    public val isEmpty: Boolean
        get() = hooksRef.load().isEmpty()

    /**
     * Registers [hook] to be notified of future [AbstractUseCaseProcessor] creations.
     * Idempotent: registering the same hook instance more than once is a no-op.
     */
    public fun register(hook: UseCaseLifecycleHook) {
        update { current ->
            if (current.any { it === hook }) current else current + hook
        }
    }

    /**
     * Unregisters [hook]. No-op if [hook] is not currently registered.
     */
    public fun unregister(hook: UseCaseLifecycleHook) {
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

    internal fun <S : State, I : UseCaseIntent<S>> notifyCreated(
        processor: UseCaseProcessor<S, I>,
    ): List<UseCaseInterceptor<S, I>> {
        if (processor is ExcludeFromHooks) return emptyList()
        val hooks = hooksRef.load()
        if (hooks.isEmpty()) return emptyList()
        val result = mutableListOf<UseCaseInterceptor<S, I>>()
        for (hook in hooks) {
            try {
                result.addAll(hook.onCreated(processor))
            } catch (throwable: Throwable) {
                KideLog.w(TAG, throwable) {
                    "UseCaseLifecycleHook.onCreated failed for ${processor::class.simpleName}"
                }
            }
        }
        return result
    }

    private fun update(transform: (List<UseCaseLifecycleHook>) -> List<UseCaseLifecycleHook>) {
        while (true) {
            val current = hooksRef.load()
            val next = transform(current)
            if (next === current || hooksRef.compareAndSet(current, next)) return
        }
    }
}
