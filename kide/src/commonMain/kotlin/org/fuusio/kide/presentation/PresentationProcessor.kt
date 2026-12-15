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

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fuusio.kide.log.logD
import org.fuusio.kide.log.logE
import org.fuusio.kide.log.logW
import kotlin.concurrent.Volatile
import kotlin.reflect.KClass

/**
 * An abstract base class that serves as the core component of the Presentation Layer that manages
 * the unidirectional data flow (MVI-like architecture) for a UI component. It handles user intents,
 * by mapping them into actions, executes the actions, and updates the UI state or emits one-time
 * side effects.
 *
 * ### Execution guarantees
 * - **No intent is dropped:** Intents are queued on an unbounded [Channel] and processed
 *   sequentially in dispatch order.
 * - **Deterministic reduction order:** Synchronous actions ([ReducerAction], [SideEffectAction],
 *   and [CompositeAction]s containing only those) execute inline on the intent-processing loop,
 *   so state reductions are applied in the exact order their intents were dispatched.
 * - **Non-blocking use cases:** An [AsyncAction] (or a [CompositeAction] containing one) is
 *   executed in its own coroutine so that long-running work never stalls the intent loop.
 *   Concurrent executions can be coalesced with a cancellation key: dispatching an action with
 *   the same key cancels the previous, still-running execution.
 * - **No side effect is lost:** Side effects are buffered on a [Channel] until a collector is
 *   attached and are delivered exactly once — including effects emitted while the UI was not
 *   collecting (for example, during a configuration change).
 * - **Errors do not kill the processor:** An exception thrown while mapping an intent or
 *   executing an action (synchronous or asynchronous) is caught, logged, reported to the
 *   [interceptors] via [KideInterceptor.onError] and to [onError], and the intent loop
 *   continues with the next intent. [CancellationException]s are rethrown as usual.
 * - **Every event is attributable:** each intent is given a [TraceContext] when the loop picks
 *   it up, installed into the coroutine context for the whole of its processing and passed to
 *   every [KideInterceptor] callback. Work an [AsyncAction] goes on to do carries it
 *   automatically, including across a `withContext`, so a recorded trace can say which
 *   interaction caused a given state change rather than only that the two happened nearby.
 * - **State changes are reported exactly once:** every transition that is actually applied —
 *   whether by a [ReducerAction] on the intent loop or by [AsyncScope.reduce] inside an
 *   [AsyncAction] — is reported to [KideInterceptor.onStateChanged] exactly once, after the
 *   new state has been published to [states]. Transformations that leave the state unchanged,
 *   and transformations discarded because another coroutine won the race, are not reported.
 *   Trace fidelity is a public contract: `kide-devtools` and its regression-test generator
 *   depend on it.
 * - **A use case can finish with a side effect:** [emit] sends a [SideEffect] from inside an
 *   [AsyncAction], after the work it reports on has completed, with the same buffering and
 *   exactly-once delivery as a [SideEffectAction] and carrying the [TraceContext] of the
 *   intent that started the action.
 * - **Observed flows live as long as the processor:** [observe] collects a [Flow] into the
 *   state in [processorScope] under a key, so a repository or clipboard flow is subscribed
 *   once, replaced when the key is reused, and canceled by [close].
 *
 * ### Threading
 * **[processorScope] must be confined to a single thread.** The default
 * ([defaultProcessorScope]) satisfies this with `Dispatchers.Main.immediate`; tests typically
 * substitute a single-threaded test dispatcher. The intent loop and the processor's internal
 * bookkeeping — the keyed-cancellation job registry and the component-processor registry — are
 * un-synchronized and rely on this. A multithreaded scope (`Dispatchers.Default`, an arbitrary
 * thread pool) is unsupported and can corrupt that bookkeeping.
 *
 * This constrains where the processor's *own* machinery runs, not where your work runs.
 * Reductions themselves are safe from any thread: an [AsyncAction] is free to
 * `withContext(Dispatchers.IO) { ... }` and call [AsyncScope.reduce] from there, and state is
 * published with a compare-and-set so concurrent reductions cannot be lost or double-reported.
 * [dispatch] is likewise safe to call from any thread.
 *
 * ### Hosting and lifecycle
 * [PresentationProcessor] is a plain class, independent of any UI or lifecycle framework. Its
 * lifetime is defined by two points: construction (the intent loop starts in [processorScope])
 * and [close] (channels are closed and the scope is canceled). Any *host* that calls [close]
 * at the end of the processor's life can own one — an AndroidX/JetBrains `ViewModel` (see
 * `ViewModelHost`, used by Kide's own navigation), a Decompose `InstanceKeeper.Instance`, or
 * a Voyager `ScreenModel`.
 *
 * @param I The type of [ViewIntent] that this processor handles. Intents represent user actions or
 * UI events.
 * @param S The type of [ViewState] that this processor manages. View state represents the current
 * state of the UI.
 * @param E The type of [SideEffect] that this processor can emit.
 * @param initialState The initial state of the UI before any intents are processed.
 */
public abstract class PresentationProcessor<I : ViewIntent, S : ViewState, E : SideEffect>(
    initialState: S,
    /**
     * The [CoroutineScope] in which the intent loop and all [AsyncAction]s run. The processor
     * owns this scope and cancels it in [close]. Defaults to a supervisor scope provided by
     * [defaultProcessorScope]; tests can inject a test scope directly.
     *
     * **Must be confined to a single thread** — see *Threading* in the class documentation.
     * `Dispatchers.Main.immediate` (the default) and single-threaded test dispatchers such as
     * `UnconfinedTestDispatcher` or `StandardTestDispatcher` qualify; `Dispatchers.Default`
     * and other pools do not.
     */
    public val processorScope: CoroutineScope = defaultProcessorScope(),
    /**
     * Interceptors to hook into the processor lifecycle (e.g. logging, time-travel).
     */
    protected val interceptors: List<KideInterceptor<I, S, E>> = emptyList(),
) : PresentationComponent, AutoCloseable {

    private val activeJobs = mutableMapOf<String, Job>()

    /**
     * Source of [TraceContext.correlationId]. A plain `var` because it is read and written only
     * from the intent loop, which is single-threaded by contract — see *Threading*. Allocating
     * in [dispatch] instead would make this shared mutable state and force an atomic into a
     * module that has none.
     */
    private var nextCorrelationId = 0L

    @Volatile
    private var intentDispatched = false
    private val intents = Channel<I>(Channel.UNLIMITED)
    private val sideEffectChannel = Channel<E>(Channel.UNLIMITED)

    private val children = mutableMapOf<KClass<*>, PresentationProcessor<*, *, *>>()

    /**
     * The flow collections started by [observe], by key. Touched only from the thread
     * [processorScope] is confined to — see *Threading* — which is why, like [activeJobs], it
     * is a plain map and completed jobs are not removed by a completion handler.
     */
    private val observations = mutableMapOf<String, Job>()

    @Volatile
    private var closed = false

    /**
     * A [Flow] that emits one-time [SideEffect]s.
     * Side effects represent UI events that are not part of the persistent state,
     * such as navigation, showing snackbars, or playing sounds.
     *
     * Effects emitted while no collector is attached are buffered and delivered when
     * collection (re)starts. Each effect is delivered exactly once, to a **single**
     * collector — collect this flow from exactly one place, typically inside
     * `repeatOnLifecycle(Lifecycle.State.STARTED)`.
     */
    public val sideEffects: Flow<E> = sideEffectChannel.receiveAsFlow()

    /**
     * A [StateFlow] that emits the current [ViewState]. UI components should observe this flow
     * to stay updated with the latest state changes.
     */
    public val states: StateFlow<S>
        get() = _states
    private val _states = MutableStateFlow(initialState)

    /**
     * The current [ViewState]. This property provides a synchronous way to access the current
     * state value held by the [states] flow.
     */
    public val state: S get() = states.value

    /**
     * The [AsyncScope] handed to one [AsyncAction], carrying the [TraceContext] of the intent
     * that produced it. Per-invocation rather than shared, because [AsyncScope.reduce] is not a
     * suspending function and so cannot read the context it is running in.
     */
    private inner class ActionScope(private val context: TraceContext?) : AsyncScope<S> {
        override val state: S get() = states.value
        override fun reduce(transform: S.() -> S) {
            reduceState(context) { currentState -> currentState.transform() }
        }
    }

    private val activeInterceptors: List<KideInterceptor<I, S, E>> = run {
        val hooked = KideHooks.notifyCreated(this)
        if (hooked.isEmpty()) interceptors else interceptors + hooked
    }

    init {
        processorScope.launch {
            for (intent in intents) {
                // Allocated here, not in dispatch: the loop is single-threaded by contract, and
                // reporting from here means the trace records the order intents were *processed*
                // in — which is the order that actually happened — and never reports an intent
                // that the processor went on to discard.
                val context = TraceContext(correlationId = nextCorrelationId++)
                activeInterceptors.forEach { it.onIntent(intent, context) }
                try {
                    // Installed for the whole of this intent's processing, so that anything the
                    // work goes on to do — including across a withContext — carries it.
                    withContext(context) {
                        this@PresentationProcessor.logD { "Processing intent: $intent" }
                        val action = map(intent)
                        activeInterceptors.forEach { it.onActionMapped(intent, action, context) }
                        when {
                            action == null ->
                                this@PresentationProcessor.logD { "Intent mapped to null action (no-op)" }
                            action.isSynchronous -> execute(action, context)
                            else -> launchAsync(intent, action, context)
                        }
                    }
                } catch (exception: CancellationException) {
                    throw exception
                } catch (throwable: Throwable) {
                    handleError(throwable, intent, context)
                }
            }
        }
    }

    /**
     * Processes the given [intent]. An [ViewIntent] is first mapped to an [Action] which is then
     * executed to either reduce the [ViewState] or to post a [SideEffect].
     *
     * Intents are queued without loss and processed sequentially in dispatch order. Safe to
     * call from any thread — the single-thread requirement applies to [processorScope], not to
     * callers.
     *
     * Dispatching after [close] is a no-op. The [interceptors] are notified by the intent loop
     * when it picks an intent up, not here, so an intent that will never be processed never
     * appears in a recorded trace — where it would be indistinguishable from one mapped to
     * `null`, or from a loop that had stalled.
     */
    public fun dispatch(intent: I) {
        if (intents.trySend(intent).isSuccess) {
            intentDispatched = true
        } else {
            logW { "Intent dispatched to a closed processor; ignoring: $intent" }
        }
    }

    /**
     * Emits a [SideEffect] from inside an [AsyncAction] — typically at the end of a [useCase],
     * once the work the effect reports on has actually completed.
     *
     * A [SideEffectAction] that follows a [useCase] in a [composite] is built from the state
     * alone, so a result the use case produced has to be smuggled to it through the state or a
     * captured variable. `emit` removes that detour: the use case reduces, then emits, in one
     * place.
     *
     * ```kotlin
     * SaveItem -> useCase {
     *     val saved = runCatching { get<SaveItemUseCase>()(state.draft) }.getOrNull()
     *     reduce { copy(isSaving = false) }
     *     emit(if (saved != null) ItemSaved(saved.uid) else ShowMessage("Could not save"))
     * }
     * ```
     *
     * Delivery is the same as for a [SideEffectAction]: buffered until a collector is attached,
     * delivered exactly once, reported to the [interceptors] via [KideInterceptor.onSideEffect].
     * Suspending only so that it can read the [TraceContext] of the intent whose action is
     * running, which is what lets a recorded trace attribute the effect to that intent; it
     * never blocks. Safe to call after a `withContext`. After [close] the effect is dropped
     * with a warning.
     *
     * @param effect The [SideEffect] to emit.
     */
    protected suspend fun emit(effect: E) {
        sendSideEffect(effect, currentCoroutineContext()[TraceContext])
    }

    /**
     * Maps the given [intent] to an [Action].
     *
     * This function is invoked on the intent-processing loop; it should return quickly and
     * must not perform long-running work. Long-running work belongs in the returned
     * [AsyncAction].
     *
     * @param intent The [ViewIntent] to be mapped.
     * @return The [Action] that corresponds to the given [intent], or `null` if the [intent]
     * cannot be mapped to any [Action].
     */
    protected abstract suspend fun map(intent: I): Action<S, E>?

    private fun launchAsync(intent: I, action: Action<S, E>, context: TraceContext) {
        val key = action.cancellationKeyOrNull
        if (key != null) {
            // [activeJobs] is a plain map and is only ever touched from here — that is, from
            // the intent loop, which is single-threaded by contract (see *Threading* in the
            // class documentation). Completed jobs are deliberately left in the map rather
            // than removed by a completion handler: `invokeOnCompletion` runs on whichever
            // thread completed or cancelled the job, which would put a concurrent writer on a
            // map that has no synchronisation. The map is bounded by the number of distinct
            // cancellation keys the processor uses — a handful of string literals in practice
            // — and cancelling an already-completed job is a no-op.
            activeJobs[key]?.let { previous ->
                logD { "Cancelling previous job for key: $key" }
                previous.cancel()
            }
            // The context is passed explicitly rather than inherited: processorScope.launch
            // builds on the *scope's* context, not the calling coroutine's, so without this the
            // asynchronous half of an intent's work would lose its correlation.
            activeJobs[key] = processorScope.launch(context) { executeGuarded(intent, action, context) }
        } else {
            processorScope.launch(context) { executeGuarded(intent, action, context) }
        }
    }

    private suspend fun executeGuarded(intent: I, action: Action<S, E>, context: TraceContext) {
        try {
            execute(action, context)
        } catch (exception: CancellationException) {
            throw exception
        } catch (throwable: Throwable) {
            handleError(throwable, intent, context)
        }
    }

    /**
     * Central error handling for exceptions thrown while mapping an intent or executing an
     * action. Logs the error, notifies the [interceptors] via [KideInterceptor.onError], and
     * finally invokes [onError]. Never lets the exception escape, so the intent-processing
     * loop keeps running.
     */
    private fun handleError(throwable: Throwable, intent: I, context: TraceContext?) {
        logE(throwable) { "Error while processing intent: $intent" }
        activeInterceptors.forEach { it.onError(throwable, intent, context) }
        onError(throwable, intent)
    }

    /**
     * Invoked when an exception is thrown while mapping [intent] or executing the action it
     * was mapped to — from both the synchronous intent-processing loop and asynchronously
     * executed [AsyncAction]s. [CancellationException]s are not reported.
     *
     * The default implementation does nothing; the error has already been logged and reported
     * to the [interceptors]. Override to, for example, reduce the state to an error state or
     * emit an error side effect.
     */
    protected open fun onError(throwable: Throwable, intent: I) {
        // By default, do nothing
    }

    /**
     * Applies [transform] to the current [ViewState] and, when the transformation actually
     * changed the state, notifies the [interceptors] exactly once — after the new state has
     * been published to [states].
     *
     * The compare-and-set retry loop is written out rather than delegating to
     * [kotlinx.coroutines.flow.update] deliberately: `update` re-evaluates its lambda when it
     * loses a race, which would re-run [transform] *and* re-report a transition that was
     * ultimately discarded. Interceptors — and therefore the `FlightRecorder` trace that agent
     * tooling reads — must only ever observe transitions that were actually applied.
     *
     * [transform] must be pure and fast; it can be evaluated more than once when another
     * coroutine wins the race.
     */
    private fun reduceState(context: TraceContext?, transform: (S) -> S) {
        while (true) {
            val currentState = _states.value
            val newState = transform(currentState)
            if (_states.compareAndSet(currentState, newState)) {
                if (newState != currentState) {
                    logD { "State updated: $newState" }
                    activeInterceptors.forEach { it.onStateChanged(currentState, newState, context) }
                }
                return
            }
        }
    }

    private suspend fun execute(action: Action<S, E>, context: TraceContext?) {
        activeInterceptors.forEach { it.onActionExecuting(action, context) }
        when (action) {
            is AsyncAction -> {
                logD { "Executing AsyncAction${action.cancellationKeyOrNull?.let { " (key: $it)" } ?: ""}" }
                action(ActionScope(context))
            }
            is CompositeAction -> {
                logD { "Executing CompositeAction with ${action.actions.size} actions" }
                action.actions.forEach { elementAction -> execute(elementAction, context) }
            }
            is ReducerAction -> {
                logD { "Executing ReducerAction" }
                reduceState(context) { currentState -> action(currentState) }
            }
            is SideEffectAction -> sendSideEffect(action(state), context)
        }
    }

    /**
     * Puts [effect] on the side-effect channel and reports it to the [interceptors]. Shared by
     * [SideEffectAction] execution and [emit], so both deliver on identical terms.
     */
    private fun sendSideEffect(effect: E, context: TraceContext?) {
        if (sideEffectChannel.trySend(effect).isSuccess) {
            logD { "Sent SideEffect: $effect" }
            activeInterceptors.forEach { it.onSideEffect(effect, context) }
        } else {
            // Only reachable once the processor is closed. Reporting the effect anyway
            // would put a delivery in the trace that never happened.
            logW { "SideEffect dropped, processor is closed: $effect" }
        }
    }

    /**
     * Synchronously computes the initial [ViewState] from a bootstrap [intent] before the first
     * composition.
     *
     * **This does not reach [map].** It is a plain, non-suspending transformation of the state,
     * so an intent handled here can only rearrange what it already carries. An intent that has to
     * *load* something — one carrying an id rather than the thing itself — has nowhere to await a
     * repository and cannot be handled here at all.
     *
     * The default returns [state] unchanged, and so does an unmatched branch of a `when` over the
     * intent type. Neither is an error, so an intent that belongs in [map] and was passed here
     * instead is silently ignored: no exception, no branch taken, and a screen that renders as
     * though it had been given nothing. [initializeWith] logs a warning when the state comes back
     * unchanged, which is the only signal this mistake produces.
     *
     * Use [dispatch] instead for anything that needs work. It is equally available before the
     * first composition — a navigation key's `setup` may call it — and it does reach [map], at
     * the cost of one composition rendered before the result lands.
     *
     * ```kotlin
     * // Carries the item: nothing to await, no flash.
     * override fun reduceInitialIntent(intent: ItemIntent): ItemViewState =
     *     when (intent) {
     *         is Initialize -> state.copy(item = intent.item)
     *         else -> state
     *     }
     *
     * // Carries only an id: belongs in map(), reached by dispatching from setup().
     * override fun setup(processor: ItemProcessor) {
     *     processor.dispatch(OpenItem(uid))
     * }
     * ```
     */
    protected open fun reduceInitialIntent(intent: I): S = state

    /**
     * Applies a bootstrap [intent] synchronously before the first screen composition.
     * Calls [reduceInitialIntent] and immediately updates the state.
     *
     * Must be invoked before any [ViewIntent] is dispatched to this processor — including any
     * [dispatch] made from the same `setup`, so call this first if a destination does both.
     *
     * @throws IllegalStateException if a [ViewIntent] has already been dispatched.
     */
    public fun initializeWith(intent: I) {
        check(!intentDispatched) {
            "initializeWith must be called before any intent is dispatched to this processor."
        }
        val initialState = reduceInitialIntent(intent)
        // A bootstrap intent that changes nothing is nearly always an intent that belonged in
        // map(): it matched no branch, or it matched one with no data to work from. Both are
        // otherwise silent, and the screen that results looks broken rather than misconfigured.
        if (initialState == state) {
            logW {
                "reduceInitialIntent left the state unchanged for $intent. Initial intents do " +
                    "not reach map(), so one that needs to load something has nowhere to await " +
                    "it. If this intent was meant to do work, dispatch() it instead — that is " +
                    "also allowed before the first composition."
            }
        }
        updateState(initialState)
    }

    /**
     * Updates the current [ViewState] to given [newState]
     */
    internal fun updateState(newState: S) {
        _states.value = newState
    }

    /**
     * `true` if [restoreState] was applied to this processor. Hosts use this to skip
     * bootstrap logic (such as [initializeWith] via a navigation key's `setup`) when the
     * state was restored from persistent storage.
     */
    public var wasRestored: Boolean = false
        private set

    /**
     * Applies a [state] restored from persistent storage (for example, after process death).
     *
     * Must be invoked before any [ViewIntent] is dispatched to this processor — typically by
     * the host immediately after construction. A restored state takes precedence over
     * bootstrap initialization; see [wasRestored].
     *
     * @throws IllegalStateException if a [ViewIntent] has already been dispatched.
     */
    public fun restoreState(state: S) {
        check(!intentDispatched) {
            "restoreState must be called before any intent is dispatched to this processor."
        }
        wasRestored = true
        updateState(state)
    }

    /**
     * Maps the current state to the state that should be persisted across process death.
     *
     * The default implementation persists the state as-is. Override to prune values that
     * `@Transient` annotations on the state class cannot express (for example, clamping a
     * large list), or return `null` to skip persisting this snapshot entirely.
     *
     * Invoked lazily by hosts at the moment the platform snapshots state — never during
     * normal state emissions.
     */
    protected open fun onSaveState(state: S): S? = state

    /**
     * Returns the state to persist for the current snapshot, as produced by [onSaveState],
     * or `null` if this snapshot should not be persisted. Called by hosts; not intended for
     * application code.
     */
    public fun stateToSave(): S? = onSaveState(state)

    /**
     * Retrieves the component [PresentationProcessor] of type [P] owned by this processor,
     * creating it with [factory] on first access.
     *
     * Component (child) processors live and die with their parent: they are retained in an
     * internal registry and closed automatically when this processor is [close]d.
     *
     * @param P The type of the component [PresentationProcessor].
     * @param processorClass The [KClass] identifying the component processor.
     * @param factory Creates the processor on first access — typically resolving it from a
     * dependency injection container.
     * @return The retained or newly created instance of [P].
     */
    @Suppress("UNCHECKED_CAST")
    protected fun <P : PresentationProcessor<*, *, *>> getComponentProcessor(
        processorClass: KClass<P>,
        factory: () -> P,
    ): P = children.getOrPut(processorClass) { factory() } as P

    /**
     * Collects [flow] for the rest of this processor's life, handing each value to [onEach]
     * in an [AsyncScope] so it can [AsyncScope.reduce] the state.
     *
     * This is the processor-side counterpart of a screen that reloads on every entry: a
     * repository, clipboard or settings flow subscribed here keeps the state current without
     * the screen having to remember to ask, and without a reload racing the composition that
     * shows its result.
     *
     * ```kotlin
     * OnLaunched -> {
     *     observe("clipboard", get<Clipboard>().content) { content ->
     *         reduce { copy(pasteableName = content?.name) }
     *     }
     *     null
     * }
     * ```
     *
     * Observations are keyed. Calling `observe` with a [key] that is already being observed
     * cancels the previous collection and starts the new one — the same replacement rule as a
     * `cancellationKey` — so switching to another folder's flow is a second call with the same
     * key, and an intent that fires on every screen entry re-subscribes harmlessly. Use
     * [isObserving] to subscribe only once, and [stopObserving] to end a collection early.
     * Every observation is cancelled by [close].
     *
     * Reductions made in [onEach] are reported to the [interceptors] like any other, with a
     * `null` [TraceContext]: a value emitted by a flow has no originating intent. For the same
     * reason an exception thrown by [onEach] or by the flow is not an intent's failure: it ends
     * that observation, is logged, and is handed to [onObservationError] rather than to
     * [onError]. The intent loop is unaffected.
     *
     * Must be called from the thread [processorScope] is confined to — from [map], from
     * `reduceInitialIntent`, or from a host's `setup` on the main thread — like every other
     * piece of the processor's own bookkeeping. See *Threading*.
     *
     * @param T The type of value [flow] emits.
     * @param key Identifies the observation; reusing it replaces the previous one.
     * @param flow The [Flow] to collect.
     * @param onEach Invoked for every value, in an [AsyncScope] over this processor's state.
     * @return The [Job] collecting [flow]; completed when the flow completes or the
     * observation is replaced, stopped or the processor closed.
     */
    @IgnorableReturnValue
    protected fun <T> observe(
        key: String,
        flow: Flow<T>,
        onEach: suspend AsyncScope<S>.(T) -> Unit,
    ): Job {
        observations[key]?.let { previous ->
            if (previous.isActive) logD { "Replacing observation for key: $key" }
            previous.cancel()
        }
        val scope = ActionScope(context = null)
        val job = processorScope.launch {
            try {
                flow.collect { value -> scope.onEach(value) }
            } catch (exception: CancellationException) {
                throw exception
            } catch (throwable: Throwable) {
                logE(throwable) { "Error while observing flow for key: $key" }
                onObservationError(throwable, key)
            }
        }
        observations[key] = job
        return job
    }

    /**
     * `true` while the flow registered under [key] by [observe] is still being collected.
     *
     * The guard for an intent that fires on every screen entry but should subscribe only
     * once: `if (!isObserving("clipboard")) observe("clipboard", ...)`.
     */
    protected fun isObserving(key: String): Boolean = observations[key]?.isActive == true

    /**
     * Cancels the observation registered under [key] by [observe].
     *
     * @return `true` if a live observation was cancelled, `false` if there was none.
     */
    @IgnorableReturnValue
    protected fun stopObserving(key: String): Boolean {
        val job = observations.remove(key) ?: return false
        val wasActive = job.isActive
        job.cancel()
        return wasActive
    }

    /**
     * Invoked when the flow observed under [key], or its `onEach`, throws. The error has
     * already been logged; the observation is over, and the intent loop is unaffected. The default does nothing. Override to, for example,
     * reduce the state to an error state or re-[observe].
     */
    protected open fun onObservationError(throwable: Throwable, key: String) {
        // By default, do nothing
    }

    /**
     * `true` once [close] has been called.
     *
     * A closed processor ignores [dispatch], emits no further states or side effects, and its
     * [processorScope] is cancelled. Debug and host tooling uses this to tell a live processor
     * from a dead one — see `DebugHandle.isClosed` in `kide-devtools`, which stops the agent
     * port from reporting a successful intent injection into a processor that can no longer
     * act on it.
     */
    public val isClosed: Boolean get() = closed

    /**
     * Ends this processor's life: closes the intent and side-effect channels, closes all
     * component processors created via [getComponentProcessor], and cancels [processorScope].
     *
     * Idempotent. Called by the host (e.g. `ViewModelHost` on ViewModel clear) — application
     * code normally never calls this directly. After closing, [dispatch] is a no-op.
     */
    override fun close() {
        if (closed) return
        closed = true
        children.values.forEach { it.close() }
        children.clear()
        activeJobs.clear()
        observations.clear()
        intents.close()
        sideEffectChannel.close()
        processorScope.cancel()
        KideHooks.notifyClosed(this)
    }
}

/**
 * Creates the default [CoroutineScope] for a [PresentationProcessor]: a [SupervisorJob] on
 * `Dispatchers.Main.immediate`.
 *
 * Note for desktop (JVM) targets: `Dispatchers.Main` requires a main-dispatcher artifact such
 * as `kotlinx-coroutines-swing` on the classpath.
 */
public fun defaultProcessorScope(): CoroutineScope =
    CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

/**
 * The cancellation key of this action, or `null` if the action does not participate in
 * keyed cancellation. Only the outermost key of a [CompositeAction] is considered.
 */
private val Action<*, *>.cancellationKeyOrNull: String?
    get() = when (this) {
        is AsyncAction<*> -> cancellationKey
        is CompositeAction<*, *> -> cancellationKey
        else -> null
    }

/**
 * Creates a [CompositeAction] that groups multiple [actions] into a single execution unit.
 *
 * This utility function allows for the sequential execution of various action types (such as
 * reducers or side effects) in response to a single intent.
 *
 * @param S The type of [ViewState] being managed.
 * @param E The type of [SideEffect] the grouped actions can produce.
 * @param cancellationKey An optional key used to manage job cancellation. If an action with the
 * same key is dispatched while a previous one is still running, the previous job will be canceled.
 * Requires at least one contained action to be asynchronous: a composite of only synchronous
 * actions runs inline on the intent-processing loop and is never launched as a cancellable job,
 * so a key on it would be silently ignored.
 * @param actions The variable list of [Action] objects to be executed.
 * @return A [CompositeAction] containing the provided [actions].
 * @throws IllegalArgumentException if a [cancellationKey] is given but no contained action is
 * asynchronous.
 */
public fun <S : ViewState, E : SideEffect> composite(
    vararg actions: Action<S, E>,
    cancellationKey: String? = null,
): CompositeAction<S, E> = CompositeAction(actions.toList(), cancellationKey)

/**
 * Creates a [ReducerAction] that encapsulates a state transformation.
 *
 * This utility function is used to define synchronous state updates by providing a [transform]
 * lambda that takes the current [ViewState] and returns a new updated [ViewState].
 *
 * @param S The type of the [ViewState].
 * @param transform A function that defines how the current state should be transformed into a new state.
 * @return A [ReducerAction] containing the state transformation logic.
 */
public fun <S : ViewState> reduce(transform: S.() -> S): ReducerAction<S> =
    ReducerAction(transform)

/**
 * A utility method for creating a [SideEffectAction] from the given [dispatch] lambda.
 *
 * The lambda is non-suspending by contract: it constructs a side-effect object from the current
 * state. It executes inline on the intent-processing loop, ordered with surrounding reducers.
 * Asynchronous work belongs in a [useCase] action.
 *
 * @param dispatch A function that takes the current [ViewState] as receiver and returns a [SideEffect].
 * @return A [SideEffectAction] that emits the produced side effect.
 */
public fun <S : ViewState, E : SideEffect> sideEffect(dispatch: S.() -> E): SideEffectAction<S, E> =
    SideEffectAction(dispatch)

/**
 * Creates an [AsyncAction] that performs an asynchronous operation to update the [ViewState].
 *
 * This function is typically used to bridge the presentation layer with asynchronous business logic.
 * It takes a [transform] lambda that receives the current state, performs asynchronous work (such as
 * network requests or database operations), and returns the new state.
 *
 * @param S The type of [ViewState] being managed.
 * @param cancellationKey An optional key used to manage job cancellation. If an action with the same
 * key is dispatched while a previous one is still running, the previous job will be canceled.
 * @param transform A suspending function that defines the logic for state transformation.
 * @return A [AsyncAction] encapsulating the provided [transform].
 */
public fun <S : ViewState> async(
    cancellationKey: String? = null,
    transform: suspend AsyncScope<S>.() -> Unit,
): AsyncAction<S> =
    AsyncAction(cancellationKey, transform)

/**
 * Creates an [AsyncAction] that performs an asynchronous operation to execute a use case
 * and to update the [ViewState] based on the received results.
 *
 * This function is typically used to bridge the presentation layer with domain layer use cases.
 * It takes a [transform] lambda that receives the current state, performs asynchronous work (such as
 * network requests or database operations), and returns the new state.
 *
 * @param S The type of [ViewState] being managed.
 * @param cancellationKey An optional key used to manage job cancellation. If an action with the same
 * key is dispatched while a previous one is still running, the previous job will be canceled.
 * @param transform A suspending function that defines the logic for state transformation.
 * @return An [AsyncAction] encapsulating the provided [transform].
 */
public fun <S : ViewState> useCase(
    cancellationKey: String? = null,
    transform: suspend AsyncScope<S>.() -> Unit,
): AsyncAction<S> =
    AsyncAction(cancellationKey, transform)
