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
package org.fuusio.kide.devtools

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import org.fuusio.kide.presentation.KideHooks
import org.fuusio.kide.presentation.KideInterceptor
import org.fuusio.kide.presentation.PresentationProcessor
import org.fuusio.kide.presentation.ProcessorLifecycleHook
import org.fuusio.kide.presentation.SideEffect
import org.fuusio.kide.presentation.ViewIntent
import org.fuusio.kide.presentation.ViewState

/**
 * A type-erased debugging handle for one attached [PresentationProcessor], giving tooling
 * (such as `KideMcpServer`) uniform access to the processor's current state, its recorded
 * trace, and intent injection — without knowing the processor's type parameters.
 */
public class DebugHandle internal constructor(
    public val name: String,
    public val processorClassName: String,
    /**
     * Fully qualified name of the [ViewIntent] type this processor accepts. Tooling reports it
     * so that a caller constructing an intent to inject knows what to build.
     */
    public val intentClassName: String,
    public val recorder: FlightRecorder<*, *, *>,
    private val stateProvider: () -> Any,
    private val closedProvider: () -> Boolean,
    private val intentTypeCheck: (Any) -> Boolean,
    private val dispatcher: (Any) -> Unit,
    internal val processorIdentity: Any? = null,
    internal val autoAttached: Boolean = false,
) {
    /**
     * Rendering of the processor's current [ViewState], scrubbed with the recorder's
     * [TraceRedactor] when configured.
     */
    public fun currentState(): String = recorder.buffer.redact(stateProvider().toString())

    /**
     * `true` if the attached processor has been closed and can no longer process intents.
     *
     * Handles are not removed automatically when a processor is closed — a destination that
     * has been popped leaves its handle in the registry until something re-attaches under the
     * same name or [KideDebug.detach] is called — so tooling should surface this rather than
     * present a dead processor as live.
     */
    public val isClosed: Boolean get() = closedProvider()

    /**
     * Dispatches [intent] to the processor, after checking that it is an instance of the
     * processor's intent type.
     *
     * The type check is done here, at the boundary, rather than being left to the cast inside
     * the handle: generics are erased, so that cast compiles to nothing and a wrong intent
     * would sail into the intent channel to fail — or silently match no branch — deep inside
     * the processor's `map()`, far from the call that caused it.
     *
     * @throws IllegalArgumentException if [intent] is not of the processor's intent type.
     * @throws IllegalStateException if the processor has already been closed. A closed
     * processor discards intents silently, so injecting into one would otherwise look like a
     * successful dispatch that mysteriously changed nothing — sending whoever is debugging
     * (often an agent) hunting for a bug in application code that does not exist.
     */
    public fun dispatch(intent: Any) {
        check(!isClosed) {
            "Processor '$name' ($processorClassName) is closed and cannot accept intents. " +
                "Its screen has most likely been popped or recreated; re-attach the current " +
                "instance with KideDebug.attach(\"$name\", ...), or drop the stale handle with " +
                "KideDebug.detach(\"$name\")."
        }
        require(intentTypeCheck(intent)) {
            "Processor '$name' accepts $intentClassName, but got " +
                "${intent::class.qualifiedName ?: intent::class.simpleName}. Check the " +
                "intent class name — kide_list_processors reports the expected type as " +
                "'intentClass', and recorded intents carry it as 'payloadClass'."
        }
        dispatcher(intent)
    }
}

/**
 * A global registry of debuggable [PresentationProcessor]s — the bridge between running
 * processors and out-of-process tooling such as the Kide MCP agent port.
 *
 * Attach a processor at construction time by passing a [FlightRecorder] into its
 * interceptors and registering the pair:
 *
 * ```kotlin
 * val recorder = FlightRecorder<SearchIntent, SearchViewState, SearchSideEffect>()
 * val processor = SearchProcessor(useCase, interceptors = listOf(recorder))
 * KideDebug.attach("search", processor, recorder)
 * ```
 *
 * Intended for debug builds; attach nothing in release builds and the registry stays empty.
 */
@OptIn(ExperimentalAtomicApi::class)
public object KideDebug {

    /**
     * Default maximum number of closed auto-attached handles retained for post-mortem
     * trace inspection before the oldest closed handles are evicted.
     */
    public const val DEFAULT_MAX_CLOSED_HANDLES: Int = 16

    private val handlesRef = AtomicReference<Map<String, DebugHandle>>(emptyMap())
    private val installedHookRef = AtomicReference<ProcessorLifecycleHook?>(null)

    /**
     * `true` if automatic processor instrumentation via [install] is currently active.
     */
    public val isInstalled: Boolean
        get() = installedHookRef.load() != null

    /**
     * Enables zero-boilerplate automatic instrumentation for every [PresentationProcessor]
     * constructed while installed (unless excluded by [filter] or implementing
     * `ExcludeFromHooks`).
     *
     * Each matching processor automatically receives a [FlightRecorder] interceptor and is
     * registered in [KideDebug] under a name produced by [nameProvider]. When a processor is
     * manually attached via [attach], any auto-attached handle for the same processor instance
     * is replaced cleanly so there are never duplicate handles.
     *
     * Calling [install] while already installed replaces the previous hook configuration.
     * Call [uninstall] to stop auto-attaching future processors (for example, in debug-menu
     * toggles, benchmarks, or test teardown).
     *
     * Intended for debug builds only.
     *
     * @param sharedBuffer Optional [TraceBuffer] shared by all auto-attached processors (and
     * optionally by `UseCaseDebug.install(sharedBuffer)` for unified cross-layer traces).
     * When `null`, each processor receives its own [TraceBuffer] with [capacity].
     * @param capacity Maximum events per processor buffer when [sharedBuffer] is `null`.
     * @param maxClosedHandles Maximum number of closed auto-attached handles retained for
     * post-mortem trace inspection. Pass `0` to detach auto-attached handles immediately on
     * `close()`. Must be non-negative.
     * @param nameProvider Derives the base handle name for a processor. Defaults to
     * [defaultProcessorName]. Live name collisions are disambiguated with `#2`, `#3`, etc.
     * @param filter Predicate deciding whether a given processor should be auto-attached.
     * Processors implementing `ExcludeFromHooks` are always skipped regardless of [filter].
     */
    public fun install(
        sharedBuffer: TraceBuffer? = null,
        capacity: Int = FlightRecorder.DEFAULT_CAPACITY,
        maxClosedHandles: Int = DEFAULT_MAX_CLOSED_HANDLES,
        nameProvider: (PresentationProcessor<*, *, *>) -> String = ::defaultProcessorName,
        filter: (PresentationProcessor<*, *, *>) -> Boolean = { true },
    ) {
        install(
            sharedBuffer = sharedBuffer,
            capacity = capacity,
            maxClosedHandles = maxClosedHandles,
            nameProvider = nameProvider,
            filter = filter,
            redactor = TraceRedactor.None,
        )
    }

    /**
     * Enables zero-boilerplate automatic instrumentation for every [PresentationProcessor]
     * constructed while installed, scrubbing recorded payloads and [DebugHandle.currentState]
     * snapshots with [redactor].
     *
     * When [sharedBuffer] is `null`, each auto-attached processor gets its own [TraceBuffer]
     * configured with [capacity] and [redactor]. When [sharedBuffer] is provided, configure
     * the redactor directly on [sharedBuffer] (`TraceBuffer(redactor = ...)`) so both
     * presentation and domain (`UseCaseDebug.install(sharedBuffer)`) recorders share the same
     * redaction policy.
     *
     * @param sharedBuffer Optional [TraceBuffer] shared by all auto-attached processors.
     * @param capacity Maximum events per processor buffer when [sharedBuffer] is `null`.
     * @param maxClosedHandles Maximum number of closed auto-attached handles retained.
     * @param nameProvider Derives the base handle name for a processor.
     * @param filter Predicate deciding whether a given processor should be auto-attached.
     * @param redactor [TraceRedactor] applied to per-processor buffers when [sharedBuffer] is
     * `null`.
     */
    public fun install(
        sharedBuffer: TraceBuffer? = null,
        capacity: Int = FlightRecorder.DEFAULT_CAPACITY,
        maxClosedHandles: Int = DEFAULT_MAX_CLOSED_HANDLES,
        nameProvider: (PresentationProcessor<*, *, *>) -> String = ::defaultProcessorName,
        filter: (PresentationProcessor<*, *, *>) -> Boolean = { true },
        redactor: TraceRedactor,
    ) {
        require(maxClosedHandles >= 0) { "maxClosedHandles must be non-negative, was $maxClosedHandles" }
        val hook = AutoAttachHook(
            sharedBuffer = sharedBuffer,
            capacity = capacity,
            maxClosedHandles = maxClosedHandles,
            nameProvider = nameProvider,
            filter = filter,
            redactor = redactor,
        )
        val previous = installedHookRef.exchange(hook)
        if (previous != null) {
            KideHooks.unregister(previous)
        }
        KideHooks.register(hook)
    }

    /**
     * Disables automatic processor instrumentation installed by [install].
     *
     * Processors already attached remain in the registry until [detach]ed or replaced; future
     * processors will not be auto-attached. Idempotent.
     */
    public fun uninstall() {
        val previous = installedHookRef.exchange(null)
        if (previous != null) {
            KideHooks.unregister(previous)
        }
    }

    /**
     * Derives a concise, human-readable handle name from a processor's class name:
     * strips a trailing `"PresentationProcessor"` or `"Processor"` suffix when present and
     * lowercases the leading character (e.g. `SearchProcessor` -> `"search"`).
     */
    public fun defaultProcessorName(processor: PresentationProcessor<*, *, *>): String {
        val raw = processor::class.simpleName ?: "processor"
        val stripped = when {
            raw.length > "PresentationProcessor".length && raw.endsWith("PresentationProcessor") ->
                raw.removeSuffix("PresentationProcessor")
            raw.length > "Processor".length && raw.endsWith("Processor") ->
                raw.removeSuffix("Processor")
            else -> raw
        }
        return stripped.replaceFirstChar { it.lowercase() }
    }

    /**
     * Registers [processor] and its [recorder] under [name], replacing any previous handle
     * with the same name (for example, after a destination is recreated).
     *
     * Reified so that the resulting handle records the processor's intent type and can reject
     * a wrongly typed injection at the boundary — see [DebugHandle.dispatch]. This matters most
     * for the MCP agent port, where the intent is reconstructed from a class name supplied by
     * the caller.
     *
     * Handles are *not* removed when a processor is closed; call [detach] when a destination
     * goes away, or check [DebugHandle.isClosed] before trusting a handle.
     *
     * @return The registered [DebugHandle].
     */
    @IgnorableReturnValue
    public inline fun <reified I : ViewIntent, S : ViewState, E : SideEffect> attach(
        name: String,
        processor: PresentationProcessor<I, S, E>,
        recorder: FlightRecorder<I, S, E>,
    ): DebugHandle = attachInternal(
        name = name,
        processor = processor,
        recorder = recorder,
        intentClassName = I::class.qualifiedName ?: I::class.simpleName ?: "unknown",
        // Captured at the call site, where I is still reified. This is what lets the handle
        // reject a wrongly typed intent before it reaches the processor.
        intentTypeCheck = { intent -> intent is I },
    )

    @PublishedApi
    @IgnorableReturnValue
    internal fun <I : ViewIntent, S : ViewState, E : SideEffect> attachInternal(
        name: String,
        processor: PresentationProcessor<I, S, E>,
        recorder: FlightRecorder<I, S, E>,
        intentClassName: String,
        intentTypeCheck: (Any) -> Boolean,
    ): DebugHandle {
        @Suppress("UNCHECKED_CAST")
        val handle = DebugHandle(
            name = name,
            processorClassName = processor::class.qualifiedName ?: "unknown",
            intentClassName = intentClassName,
            recorder = recorder,
            stateProvider = { processor.state },
            closedProvider = { processor.isClosed },
            intentTypeCheck = intentTypeCheck,
            // Safe: DebugHandle.dispatch runs intentTypeCheck before calling this.
            dispatcher = { intent -> processor.dispatch(intent as I) },
            processorIdentity = processor,
            autoAttached = false,
        )
        update { current ->
            // If this processor was already auto-attached under a generated name, replace that
            // entry so explicit KideDebug.attach always takes precedence without duplicates.
            val withoutAuto = current.filterValues { !(it.autoAttached && it.processorIdentity === processor) }
            withoutAuto + (name to handle)
        }
        return handle
    }

    @IgnorableReturnValue
    internal fun <I : ViewIntent, S : ViewState, E : SideEffect> attachAuto(
        baseName: String,
        processor: PresentationProcessor<I, S, E>,
        recorder: FlightRecorder<I, S, E>,
    ): DebugHandle {
        val resolvedIntent = resolveIntentType(processor)
        var attached: DebugHandle? = null
        update { current ->
            // If already explicitly attached, do not overwrite or duplicate.
            val existingExplicit = current.values.firstOrNull {
                !it.autoAttached && it.processorIdentity === processor
            }
            if (existingExplicit != null) {
                attached = existingExplicit
                return@update current
            }
            val chosenName = chooseAutoName(baseName, current)
            @Suppress("UNCHECKED_CAST")
            val handle = DebugHandle(
                name = chosenName,
                processorClassName = processor::class.qualifiedName ?: "unknown",
                intentClassName = resolvedIntent.className,
                recorder = recorder,
                stateProvider = { processor.state },
                closedProvider = { processor.isClosed },
                intentTypeCheck = resolvedIntent.typeCheck,
                dispatcher = { intent -> processor.dispatch(intent as I) },
                processorIdentity = processor,
                autoAttached = true,
            )
            attached = handle
            current + (chosenName to handle)
        }
        return attached!!
    }

    private fun chooseAutoName(baseName: String, current: Map<String, DebugHandle>): String {
        val existing = current[baseName]
        if (existing == null || existing.isClosed) return baseName
        var suffix = 2
        while (true) {
            val candidate = "$baseName#$suffix"
            val candidateHandle = current[candidate]
            if (candidateHandle == null || candidateHandle.isClosed) return candidate
            suffix++
        }
    }

    private fun pruneClosedAutoHandles(closedProcessor: PresentationProcessor<*, *, *>, maxClosedHandles: Int) {
        update { current ->
            if (maxClosedHandles == 0) {
                current.filterValues { !(it.autoAttached && it.processorIdentity === closedProcessor) }
            } else {
                val closedAutoKeys = current.entries
                    .filter { [_, handle] -> handle.autoAttached && handle.isClosed }
                    .map { it.key }
                val excess = closedAutoKeys.size - maxClosedHandles
                if (excess <= 0) {
                    current
                } else {
                    val toDrop = closedAutoKeys.take(excess).toSet()
                    current.filterKeys { it !in toDrop }
                }
            }
        }
    }

    private class AutoAttachHook(
        private val sharedBuffer: TraceBuffer?,
        private val capacity: Int,
        private val maxClosedHandles: Int,
        private val nameProvider: (PresentationProcessor<*, *, *>) -> String,
        private val filter: (PresentationProcessor<*, *, *>) -> Boolean,
        private val redactor: TraceRedactor,
    ) : ProcessorLifecycleHook {

        override fun <I : ViewIntent, S : ViewState, E : SideEffect> onCreated(
            processor: PresentationProcessor<I, S, E>,
        ): List<KideInterceptor<I, S, E>> {
            if (!filter(processor)) return emptyList()
            val buffer = sharedBuffer ?: TraceBuffer(capacity = capacity, redactor = redactor)
            val recorder = FlightRecorder<I, S, E>(buffer)
            attachAuto(nameProvider(processor), processor, recorder)
            return listOf(recorder)
        }

        override fun onClosed(processor: PresentationProcessor<*, *, *>) {
            pruneClosedAutoHandles(processor, maxClosedHandles)
        }
    }

    /**
     * Removes the handle registered under [name], if any.
     */
    public fun detach(name: String) {
        update { it - name }
    }

    /**
     * A snapshot of all registered handles, keyed by name.
     */
    public fun handles(): Map<String, DebugHandle> = handlesRef.load()

    /**
     * Returns the handle registered under [name], or `null`.
     */
    public fun handle(name: String): DebugHandle? = handlesRef.load()[name]

    private fun update(transform: (Map<String, DebugHandle>) -> Map<String, DebugHandle>) {
        while (true) {
            val current = handlesRef.load()
            if (handlesRef.compareAndSet(current, transform(current))) return
        }
    }

}
