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

package org.fuusio.kide.domain.usecase.devtools

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import org.fuusio.kide.devtools.TraceBuffer
import org.fuusio.kide.domain.entity.State
import org.fuusio.kide.domain.usecase.UseCaseHooks
import org.fuusio.kide.domain.usecase.UseCaseIntent
import org.fuusio.kide.domain.usecase.UseCaseInterceptor
import org.fuusio.kide.domain.usecase.UseCaseLifecycleHook
import org.fuusio.kide.domain.usecase.UseCaseProcessor

/**
 * Enables zero-boilerplate automatic domain-layer tracing for every `AbstractUseCaseProcessor`
 * constructed while installed.
 *
 * Pair with `KideDebug.install(sharedBuffer = buffer)` using the same [TraceBuffer] so that
 * presentation-layer and domain-layer events land in one causally ordered stream without
 * passing `UseCaseFlightRecorder` into every use-case processor constructor:
 *
 * ```kotlin
 * // Application.onCreate() (debug builds only):
 * val sharedBuffer = TraceBuffer()
 * KideDebug.install(sharedBuffer = sharedBuffer)
 * UseCaseDebug.install(buffer = sharedBuffer)
 * KideMcpServer.start(this)
 * ```
 *
 * Processors implementing `ExcludeFromHooks` or rejected by [filter] are skipped.
 */
@OptIn(ExperimentalAtomicApi::class)
public object UseCaseDebug {

    private val installedHookRef = AtomicReference<UseCaseLifecycleHook?>(null)

    /**
     * `true` if automatic use-case instrumentation via [install] is currently active.
     */
    public val isInstalled: Boolean
        get() = installedHookRef.load() != null

    /**
     * Installs a [UseCaseLifecycleHook] that attaches a [UseCaseFlightRecorder] writing into
     * [buffer] to every matching `AbstractUseCaseProcessor` constructed while installed.
     *
     * Calling [install] while already installed replaces the previous hook configuration.
     * Call [uninstall] to disable automatic use-case hooking.
     *
     * @param buffer The [TraceBuffer] that recorded domain events will be written to.
     * @param filter Predicate deciding whether a given [UseCaseProcessor] should be instrumented.
     * Processors implementing `ExcludeFromHooks` are always skipped regardless of [filter].
     */
    public fun install(
        buffer: TraceBuffer,
        filter: (UseCaseProcessor<*, *>) -> Boolean = { true },
    ) {
        val hook = object : UseCaseLifecycleHook {
            override fun <S : State, I : UseCaseIntent<S>> onCreated(
                processor: UseCaseProcessor<S, I>,
            ): List<UseCaseInterceptor<S, I>> {
                if (!filter(processor)) return emptyList()
                return listOf(UseCaseFlightRecorder(buffer))
            }
        }
        val previous = installedHookRef.exchange(hook)
        if (previous != null) {
            UseCaseHooks.unregister(previous)
        }
        UseCaseHooks.register(hook)
    }

    /**
     * Disables automatic use-case instrumentation installed by [install]. Idempotent.
     */
    public fun uninstall() {
        val previous = installedHookRef.exchange(null)
        if (previous != null) {
            UseCaseHooks.unregister(previous)
        }
    }
}
