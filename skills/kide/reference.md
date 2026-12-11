# Kide API reference (for agents)

Deeper details behind [SKILL.md](SKILL.md). Package root: `org.fuusio.kide`.

## Artifacts

`org.fuusio.kide:<module>` — `kide` (core, depends only on kotlinx-coroutines),
`kide-navigation` (Navigation 3 + Compose), `kide-clean-architecture`, `kide-koin`,
`kide-devtools`, `kide-clean-architecture-devtools`, `kide-decompose`, `kide-voyager`.
Targets: Android, JVM desktop, iOS.

`kide-appstate` is separate and **experimental**: its own pre-release version (not the
version of the modules above), Android and JVM only. See *AppState* below.

## PresentationProcessor<I : ViewIntent, S : ViewState, E : SideEffect>

Constructor: `(initialState: S, processorScope: CoroutineScope = defaultProcessorScope(), interceptors: List<KideInterceptor<I, S, E>> = emptyList())`

| Member | Purpose |
|---|---|
| `dispatch(intent)` | Queue an intent (lossless FIFO; no-op after `close()`; safe from any thread) |
| `isClosed` | `true` once `close()` has run |
| `states: StateFlow<S>` / `state: S` | Observe / read current state |
| `sideEffects: Flow<E>` | Buffered, exactly-once, **single collector** |
| `map(intent): Action<S, E>?` | abstract; pattern-match intent → action (`null` = no-op) |
| `initializeWith(intent)` / `reduceInitialIntent` | synchronous bootstrap before first composition; **does not reach `map()`** — an intent needing suspending work must be `dispatch`ed instead (legal from a nav key's `setup`). Warns when the state comes back unchanged |
| `restoreState(state)` / `wasRestored` | host-applied persisted state (before any dispatch) |
| `onSaveState(state): S?` | prune/veto a persistence snapshot (open; default = as-is) |
| `onError(throwable, intent)` | open hook; called after logging + interceptors |
| `emit(effect)` | *(2.2.0)* `protected suspend`; send a side effect from inside `async`/`useCase`, after the work — same delivery as `sideEffect { }`, carries the intent's `TraceContext` |
| `observe(key, flow) { value -> reduce { … } }` | *(2.2.0)* collect a flow into state for the processor's life; keyed, **replaces** a live observation under the same key; cancelled by `close()` |
| `isObserving(key)` / `stopObserving(key)` | *(2.2.0)* once-only guard / early cancel for `observe` |
| `onObservationError(throwable, key)` | *(2.2.0)* open hook when an observed flow or its `onEach` throws; not `onError` |
| `getComponentProcessor(kclass) { factory }` | child processors, closed with the parent |
| `close()` | idempotent end-of-life; cancels scope, closes channels |

### Threading

`processorScope` **must be single-threaded** (`Dispatchers.Main.immediate` by default;
`UnconfinedTestDispatcher`/`StandardTestDispatcher` in tests). Never pass
`Dispatchers.Default` or a thread pool. This constrains the processor's own machinery only —
`dispatch(intent)` is safe from any thread, and an `async { }` / `useCase { }` body may
`withContext(Dispatchers.IO) { ... }` and call `reduce { }` from there; state is published
with a compare-and-set.

### Execution guarantees

Intents process sequentially in dispatch order. Synchronous actions (`ReducerAction`,
`SideEffectAction`, all-sync `CompositeAction`) run inline on the loop — reductions apply
in exact dispatch order. `AsyncAction` runs in its own coroutine (never stalls the loop);
same `cancellationKey` cancels the previous still-running execution. Side effects buffer
until collected, delivered exactly once. Exceptions in `map()` or actions are caught,
logged, sent to `KideInterceptor.onError` + `onError`, and the loop continues
(`CancellationException` rethrown). Every applied state transition is reported to
interceptors exactly once, after publication; no-op reductions and reductions that lost a
compare-and-set race are not reported.

### Trace context

`TraceContext(correlationId)` is a `CoroutineContext.Element` the loop creates per intent and
installs for that intent's whole processing — including the coroutine an `AsyncAction` runs in,
and anything it reaches through `withContext`. Every interceptor callback in both layers
receives it; `currentTraceContext()` reads it from suspending code. `null` means no originating
intent (startup work, a flow emitting on its own). Ids are per-processor, not global.

### Action builders (top-level functions)

```kotlin
reduce<S> { copy(...) }                       // ReducerAction — pure, fast, inline
sideEffect<S, E> { SomeEffect(field) }        // SideEffectAction — constructs effect from state
async<S>(cancellationKey = "k") { ... }       // AsyncAction — suspend; use reduce { } inside
useCase<S>(cancellationKey = "k") { ... }     // alias of async, signals domain-layer call
composite(a, b, cancellationKey = "k")        // sequential group; async if any member is
```

**These are top-level functions and must be imported** (`org.fuusio.kide.presentation.reduce`
and friends). Inside `async`/`useCase` the receiver is `AsyncScope<S>`, whose `reduce { }`
member shadows the builder — which is why a missing import only breaks at the top level of
`map()`, and breaks confusingly (Kotlin falls through to `Iterable.reduce`).

`AsyncScope<S>` gives `state` (fresh snapshot) and `reduce { }` (compare-and-set).

A use case that ends with a side effect uses the processor's own `emit`, not a trailing
`sideEffect { }` in a `composite` — that one is built from the state alone and cannot see the
use case's result:

```kotlin
SaveItem -> useCase {
    val saved = runCatching { get<SaveItemUseCase>()(state.draft) }.getOrNull()
    reduce { copy(isSaving = false) }
    emit(if (saved != null) ItemSaved(saved.uid) else ShowMessage("Could not save"))
}
```

State that mirrors a repository is observed, not reloaded on every screen entry:

```kotlin
OnLaunched -> {
    if (!isObserving("items")) observe("items", repo.observeAll()) { items ->
        reduce { copy(items = items) }
    }
    null
}
FolderOpened -> {
    observe("items", repo.observeIn(intent.folderUid)) { items -> reduce { copy(items = items) } }
    null                                        // same key: the previous folder's flow is cancelled
}
```

A `cancellationKey` on a composite with no async member throws `IllegalArgumentException` from
every construction path — the key would otherwise be silently ignored.

## Navigation (`kide-navigation`)

- `ScreenNavKey<T>`: `serialKey` (stable literal), `screen`, `createProcessor()` (fresh
  instance), optional `setup(processor)` (bootstrap; skipped when restored), optional
  `saveArgs()`/`restoreArgs(args)` (nav-argument persistence), optional
  `stateSerializer` (ViewState persistence), optional `onBack(backStack)`.
- `ScreenNavKeyRegistry.register(key)` — at startup, before composition.
- `rememberAppNavBackStack(vararg keys)` + `AppNavigation(backStack, callbacks)`.
- `NavBackStack.navigateTo(key)` (clears stack) vs `pushTo(key)` (pushes).
- `ScreenContext<T>`: `processor`, `backStack`, `onBack`, `navigateTo(key)`,
  `callback(name)` / `openMenu()`.
- `CollectSideEffects(processor, minActiveState = STARTED) { effect -> … }` *(2.3.0)* —
  the way to consume `sideEffects` in a screen: collects only while the lifecycle is at
  least `minActiveState`, leaves effects buffered otherwise; `onEffect` may suspend.
- Retention: one `ViewModelHost` per destination (config-change safe); back stack and
  opted-in ViewStates survive process death.

## Persistence

ViewState: `@Serializable` state class, `@Transient` (with defaults) for ephemera,
`stateSerializer` override on the nav key. Snapshots are lazy (taken only when the
platform saves state); restore happens before first composition; decode failure logs a
warning and starts fresh. Decompose:
`retainedProcessor(key, stateKeeper, stateSerializer) { factory() }`. Keep snapshots
small (Android transaction limits) — persist inputs, not result lists.

## Observability & error handling

- `KideInterceptor<I, S, E>`: `onIntent(intent, context)`,
  `onActionMapped(intent, action, context)`, `onActionExecuting(action, context)`,
  `onStateChanged(old, new, context)`, `onSideEffect(effect, context)`,
  `onError(throwable, intent, context)` — every callback takes a trailing
  `context: TraceContext?`, all have empty defaults; pass instances via the processor
  constructor. Callbacks fire on the intent loop in processing order, `onIntent` included.
  (`PresentationProcessor.onError(throwable, intent)`, the processor's own hook for
  application code, is a different thing and takes no context.)
- `KideLog`: assign `KideLog.logger = KideLogger { level, tag, msg, thr -> ... }`
  (SAM), set `KideLog.minLevel` (`LogLevel.Verbose..Error`, `None` disables). In-class
  extensions `logV/logD/logI/logW/logE { }` derive the tag from the receiver class and
  evaluate messages lazily.

## DevTools (`kide-devtools`)

- `TraceRedactor` (SAM interface) — scrubs sensitive data from rendered payloads and state
  snapshots *before* they enter `TraceBuffer`, `DebugHandle.currentState()`, or
  `TraceTestGenerator` scaffolds. `TraceRedactor.None`, `TraceRedactor.fields(vararg fieldNames, replacement = "[REDACTED]", ignoreCase = true)`
  (boundary- and balanced-bracket-aware for Kotlin `data class` `toString()`), composable with `+`.
  Throwing redactors are caught, logged, and replaced with `"[REDACTION_FAILED]"`.
- `TraceBuffer(capacity = 500)` / `TraceBuffer(capacity = 500, redactor = ...)` — the ordered
  event log. `events`, `record(...)`, `toJson(limit)`, `clear()`, `redactor`. Several recorders
  can share one and produce a single stream; kept sorted by `seq` even under concurrent recording.
- `TraceEvent`: `seq`, `timestamp`, `type`, `payload`, `payloadClass`, `previousState`,
  `correlationId` (groups one interaction; nullable), `source` (`Presentation` / `Domain`).
- `FlightRecorder<I, S, E>(buffer = TraceBuffer())` — presentation interceptor writing to a
  buffer. `FlightRecorder(capacity = n)` gives it a buffer of its own. `events`,
  `toJson(limit)`, `clear()` delegate.
- `UseCaseFlightRecorder<S, I>(buffer)` (module `kide-clean-architecture-devtools`) — the
  domain-layer counterpart. Pass the *same* buffer to get one merged trace.
- `KideHooks` / `ProcessorLifecycleHook` / `ExcludeFromHooks` (module `kide`) — process-level
  lifecycle hooks (`register`, `unregister`, `clear`, `isEmpty`) consulted on every
  `PresentationProcessor` construction and `close()`. Processors implementing
  `ExcludeFromHooks` bypass global hooks. `UseCaseHooks` / `UseCaseLifecycleHook`
  (module `kide-clean-architecture`) is the domain-layer counterpart.
- `KideDebug.install(sharedBuffer = null, capacity = 500, maxClosedHandles = 16, nameProvider = ::defaultProcessorName, filter = { true })`
  (and overload adding `redactor: TraceRedactor`) — installs a `ProcessorLifecycleHook` that
  auto-attaches a `FlightRecorder` to every matching `PresentationProcessor`, resolves its
  concrete `ViewIntent` type on JVM/Android, disambiguates live name collisions (`#2`, `#3`),
  bounds retained closed handles, and applies `redactor` to per-processor buffers and
  `DebugHandle.currentState()`. When `sharedBuffer` is provided, configure `redactor` on
  `sharedBuffer` directly (`TraceBuffer(redactor = ...)`) so both layers share it.
  `KideDebug.uninstall()` disables auto-hooking; `KideDebug.isInstalled` reports state.
- `UseCaseDebug.install(buffer, filter = { true })` / `uninstall()` / `isInstalled`
  (module `kide-clean-architecture-devtools`) — auto-attaches a `UseCaseFlightRecorder(buffer)`
  to every matching `AbstractUseCaseProcessor`.
- `KideDebug.attach(name, processor, recorder)` — `inline`/`reified`, so the handle records the
  intent type and rejects a wrongly typed injection; replaces any auto-attached handle for the
  same processor instance. `detach(name)`, `handle(name)`, `handles()`. `DebugHandle`:
  `currentState()`, `isClosed`, `intentClassName`, `dispatch`.
- `KideMcpServer.start(port = 8765): Boolean` / `start(port = 8765, autoAttach: Boolean): Boolean`
  (JVM) and `start(context, port = 8765): Boolean` / `start(context, port = 8765, autoAttach: Boolean): Boolean`
  (Android; refuses unless debuggable). Defaults to `autoAttach = true` (calling
  `KideDebug.install()` unless already installed, and uninstalling on `stop()`); pass
  `autoAttach = false` to disable automatic hooking in debug builds. Never throws — `false`
  means the port could not be bound and the app runs on without an agent port. Loopback-only;
  debug builds only. MCP tools: `kide_list_processors`, `kide_get_state`, `kide_get_trace`,
  `kide_clear_trace`, `kide_dispatch_intent(processor, intent_class, intent_json)`,
  `kide_export_regression_test`.
- `KideDevToolsInterceptor(processorName, host, port, ...)` streams events to a desktop
  `KideDevToolsServer(port)` console.

## Clean Architecture module (`kide-clean-architecture`)

Markers: `Repository`, `Service`, `DataSource`, `Manager`, layer `*Component` interfaces.
Bases with a `dispatch { }` coroutine helper: `AbstractRepository`, `AbstractService`,
`AbstractManager`, `AbstractDataSource`. Use cases: `UseCaseIntent<S>`,
`UseCaseProcessor<S, I>` with `state` / `stateFlow` / `suspend dispatch(intent)` /
`interceptors`, base `AbstractUseCaseProcessor(initialState, interceptors = emptyList())`
implementing `suspend map(intent)` with `suspend reduce { }` (preferred) or
`suspend reduce(state)` (unconditional overwrite — unsafe on a shared processor).

`dispatch` is **not** a queued loop like the presentation layer's: concurrent calls interleave
with no ordering guarantee, and an exception is reported to `interceptors` and then **rethrown**
rather than swallowed. Called from an `AsyncAction`, the presentation processor's guard catches
it, so a domain failure appears in the trace from both layers.

`UseCaseInterceptor<S, I>`: `onIntent(intent, context)`,
`onStateChanged(old, new, context)`, `onError(throwable, intent, context)` — three callbacks,
since the domain has no actions to map and no side effects.
`Feature`/`ApplicationFeature` (+ `KoinFeature` in `kide-koin`) structure app assembly:
each feature registers nav keys in `initialize()` and provides a Koin module.

## Hosts

`ViewModelHost` (used by `AppNavigation` automatically) · Decompose
`InstanceKeeper.retainedProcessor(key) { }` or the persistence overload · Voyager
`ScreenModelHost`. A host owns the processor's lifetime and calls `close()` exactly once.

## AppState (`kide-appstate`, experimental)

Jetpack AppState bridge. Alpha upstream, so: own version (`2.4.0-alpha02`, see
`kide-appstate/CHANGELOG.md`), Android + JVM only, every declaration needs
`@OptIn(ExperimentalKideAppStateApi::class)`, API may change in any release. Add it only
when the user asks for AppState; never as a default. Needs the Compose compiler plugin in
the module that calls `transformFlow`, and `google()` in repositories.

Package `org.fuusio.kide.appstate`:

- `transformFlow(dispatcher = Dispatchers.Default) { @Composable block }: Flow<T>` — cold;
  each collection runs the block in a headless composition and emits its latest result,
  conflated and distinct-until-changed. Read Compose `State` with `.value`, flows with
  `collectAsState()`.
- `State<T>.asFlow(): Flow<T>` — one `State` as a flow.

Use only as the flow of `observe(key, flow) { value -> reduce { … } }`. That keeps every
guarantee: reductions go through the normal path (interceptors, trace, agent port, `null`
correlation id), `close()` and key reuse dispose the composition, a throwing block reaches
`onObservationError`.

Do not use it for intents, side effects, or anything that must be seen value by value — it
skips intermediate values. The block must only compute its result: it is a composable and
may run any number of times, so no logging, counting, dispatching or `State` writes in it. Do not put `MutableState` in a `ViewState`, and do not read the
processor's own `state` inside the block expecting recomposition (use
`states.collectAsState()`). Screen-state persistence is unchanged (`stateSerializer`).

Test deterministically with `transformTest { }` from
`androidx.appstate.transform:transform-testing`: pass `testDispatcher` to both
`transformFlow` and the processor scope, then `advance()` after each write.

`kide-clean-architecture-appstate` (same version, package
`org.fuusio.kide.appstate.statestore`) publishes domain state the other way:

- `UseCaseProcessor.mirrorTo(stateStore, key, scope): Job` — one-way mirror of the
  processor's state into an AppState `StateStore` key; readers use
  `stateStore.getState(key)`. The processor stays the only writer.
- `UseCaseProcessor.mirrorTo(stateStore, key, scope) { stored -> intent? }` — same, plus
  restore for a `PersistToDataStore` key: a value the mirror did not write is dispatched to
  the processor as the returned intent (`null` ignores it).

Call it once at application start, before anything reads the key (first access to a key is
not thread-safe). Never write the key elsewhere; `StateStore.updateState` is not atomic.
The key's default should equal the processor's initial state. Persistence is Android-only.
