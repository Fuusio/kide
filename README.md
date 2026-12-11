# Kide

![Kide logo](./images/logo_kide_128x128.png)

[![Build](https://github.com/Fuusio/kide/actions/workflows/build.yml/badge.svg)](https://github.com/Fuusio/kide/actions/workflows/build.yml)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](https://opensource.org/license/apache-2-0)

**The First AI-Agent Native MVI Architecture for Kotlin Multiplatform (KMP).**

Kide is a modern, strict MVI (Model–View–Intent) and Clean Architecture library built specifically for the era of AI-assisted development. 
Targeting **Android**, **iOS**, and **JVM (desktop)**, it integrates seamlessly with Compose Multiplatform, Navigation 3, Koin, Decompose, and Voyager.

The library takes its name and logo from the Finnish word for "crystal": *kide*, reflecting its transparent, predictable, and indestructible architecture.

## Documentation

For a comprehensive overview of core concepts, architecture diagrams, and practical instructions for development, debugging, and testing, check out the [Kide Developer Guide](docs/kide_guide.md).

## Why Kide?

*   **Built for AI Agents:** Kide is the first architecture that ships with an embedded Model Context Protocol (MCP) server and a causal `FlightRecorder`. Your AI agent can connect directly to your running app, dispatch intents, read state traces, find bugs, and instantly generate regression tests.
*   **Bulletproof Execution:** Say goodbye to dropped UI events. Kide guarantees lossless intent queues, deterministic synchronous reductions, and exactly-once side-effect delivery. The core processor is guarded; errors won't crash your intent loop.
*   **Pure Kotlin Multiplatform:** Written entirely in Kotlin without Android-specific UI dependencies in its core, ensuring 100% logic sharing across iOS, Android, and Desktop.
*   **(Optional) Clean Architecture Included:** Comes with out-of-the-box scaffolding for domain-driven design, bridging your UI cleanly to asynchronous use cases.
*   **(Optional) Modern Compose Navigation:** Ships optional Compose Multiplatform integration built on the modern Navigation 3 API. Its modular, `ScreenNavKey`-based design keeps each destination self-contained — a type-safe key ties a screen to its processor, so features register their own destinations independently, arguments and back stack survive process death, and navigation stays decoupled and testable without a central navigation graph.

Kide's AI-first debugging approach (`FlightRecorder`, interceptors, and MCP agent ports) is something none of the other current MVI libraries offer. As AI coding assistants become mandatory tools for development teams, an architecture built specifically to be understood and debugged by AI is a massive strategic advantage.

---

## Agent-Native Debugging

Classic MVI debug tooling renders a GUI for human eyes. Kide goes further by targeting the entity that increasingly does your debugging: **your AI coding agent**. 

Using the `kide-devtools` module, Kide keeps a queryable, causally ordered trace of every processor's life. An embedded MCP server exposes your *running app* as agent tools — with zero per-screen boilerplate:

```kotlin
// In your debug builds (e.g. Application.onCreate):
KideMcpServer.start(context) // automatically attaches every PresentationProcessor
```

Need to disable automatic hooking in debug mode (for example, during profiling or on sensitive/high-frequency screens)? Pass `autoAttach = false`, supply a `filter` via `KideDebug.install(filter = { ... })`, or implement `ExcludeFromHooks` on individual processors.

**What can your agent do?**
Connect your agent (like Claude or Antigravity) to `http://localhost:8765/mcp`. 
You can now simply ask: *"Why is `isLoading` stuck on the search screen?"* 
Your agent will read the trace, correlate it with your source code, reproduce the bug by dispatching live intents into your emulator, and generate a Kotest replay scaffold for you automatically.

---

## Modules

Kide is highly decoupled. Use only what you need:

| Module | Contents | Depends on |
|---|---|---|
| `kide` | Core MVI engine: `PresentationProcessor`, actions, interceptors, `KideHooks`, `KideLog` | kotlinx-coroutines |
| `kide-navigation` | Navigation 3 based navigation: `ScreenNavKey`, `AppNavigation`, back-stack persistence | `kide`, Compose, Navigation 3 |
| `kide-clean-architecture` | Clean Architecture building blocks: use cases, `UseCaseHooks`, repositories, services, features | kotlinx-coroutines |
| `kide-koin` | Koin dependency-injection helpers | Koin |
| `kide-test` | Fluent testing DSL for `PresentationProcessor` | `kide`, Turbine, kotlinx-coroutines-test |
| `kide-clean-architecture-test` | Testing DSL for `UseCaseProcessor` | `kide-clean-architecture`, Turbine, kotlinx-coroutines-test |
| `kide-devtools` | Debug tooling: `TraceBuffer`, `TraceRedactor`, `FlightRecorder`, `KideDebug` auto-attachment, MCP agent port, console streaming | `kide`, kotlinx-serialization |
| `kide-clean-architecture-devtools` | `UseCaseFlightRecorder` & `UseCaseDebug` — records domain events into the same `TraceBuffer` as the UI | `kide-clean-architecture`, `kide-devtools` |
| `kide-decompose` | `InstanceKeeperHost` for hosting processors in Decompose | `kide`, Essenty |
| `kide-voyager` | `ScreenModelHost` for hosting processors in Voyager | `kide`, Voyager |
| `kide-clean-architecture-appstate` | **Experimental.** `mirrorTo` publishes a use-case processor's domain state into an AppState `StateStore`. Android and JVM only; released with `kide-appstate` | `kide-clean-architecture`, `kide-appstate`, AppState StateStore (alpha) |
| `kide-appstate` | **Experimental.** Jetpack AppState bridge: `transformFlow` feeds Compose `State` and headless compositions into a processor. Android and JVM only; [versioned separately](#experimental-jetpack-appstate-kide-appstate) | `kide`, Compose runtime, AppState (alpha) |
| `app` | Sample Android application exercising the full stack | all of the above |

## Installation

Kide is published to **Maven Central** under the group `org.fuusio.kide`. The latest
release is **2.5.0**.

[![Maven Central](https://img.shields.io/maven-central/v/org.fuusio.kide/kide.svg?label=Maven%20Central)](https://central.sonatype.com/search?q=org.fuusio.kide)

### 1. Add Maven Central

Make sure `mavenCentral()` is in your repositories (in `settings.gradle.kts`):

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}
```

### 2. Declare the dependencies

Add only the modules you need. In a Kotlin Multiplatform project, put the shared modules
in `commonMain`:

```kotlin
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation("org.fuusio.kide:kide:2.5.0")                     // Core MVI engine
            implementation("org.fuusio.kide:kide-navigation:2.5.0")          // Navigation 3
            implementation("org.fuusio.kide:kide-clean-architecture:2.5.0")  // Clean Architecture
            implementation("org.fuusio.kide:kide-koin:2.5.0")                // Koin DI helpers
            implementation("org.fuusio.kide:kide-decompose:2.5.0")           // Decompose host
            implementation("org.fuusio.kide:kide-voyager:2.5.0")             // Voyager host
        }
        commonTest.dependencies {
            implementation("org.fuusio.kide:kide-test:2.5.0")                     // Presentation testing DSL
            implementation("org.fuusio.kide:kide-clean-architecture-test:2.5.0")  // Use-case testing DSL
        }
    }
}
```

For debug builds only, add the agent-native debug tooling:

```kotlin
// e.g. an androidMain / debug source set
implementation("org.fuusio.kide:kide-devtools:2.5.0")

// Add this too if you use kide-clean-architecture and want domain-layer events
// in the same trace as the UI events that caused them:
implementation("org.fuusio.kide:kide-clean-architecture-devtools:2.5.0")
```

For a single-platform (e.g. Android-only) project, declare them in the regular
`dependencies { }` block instead:

```kotlin
dependencies {
    implementation("org.fuusio.kide:kide:2.5.0")
    testImplementation("org.fuusio.kide:kide-test:2.5.0")
}
```

### Experimental: Jetpack AppState (`kide-appstate`)

[Jetpack AppState](https://developer.android.com/topic/libraries/architecture/appstate) is
in alpha, so its Kide integration is too. `kide-appstate` is **not** part of the stable
release above: it has its own pre-release version, its own
[changelog](kide-appstate/CHANGELOG.md) and its own `kide-appstate-<version>` tags, and it
is exempt from Kide's Semantic Versioning promise. No other Kide module depends on it, so
leaving it out leaves AppState out of your build entirely.

```kotlin
implementation("org.fuusio.kide:kide-appstate:2.4.0-alpha02")
// Optional: publish a use case's domain state into an AppState StateStore
implementation("org.fuusio.kide:kide-clean-architecture-appstate:2.4.0-alpha02")
```

It currently targets **Android and JVM**; a multiplatform project with iOS targets cannot
declare it in `commonMain` yet. AppState is published to Google's Maven repository, so
`google()` is required — on desktop too.

`transformFlow` turns a headless AppState composition into a cold `Flow`, which the
processor's existing `observe` collects:

```kotlin
@OptIn(ExperimentalKideAppStateApi::class)
override suspend fun map(intent: DashboardIntent) = when (intent) {
    OnLaunched -> {
        if (!isObserving("inputs")) {
            observe("inputs", transformFlow {
                val tasks by tasksRepository.tasks.collectAsState(emptyList())
                DashboardInputs(online = networkMonitor.isOnline.value, tasks = tasks)
            }) { inputs ->
                reduce { copy(online = inputs.online, tasks = inputs.tasks) }
            }
        }
        null
    }
    // …
}
```

To let other parts of the process read a use case's domain state as Compose `State` —
another activity, a service, a widget — add `kide-clean-architecture-appstate` (same
version) and mirror the processor into an AppState `StateStore` once, at application
start:

```kotlin
savedProjectsProcessor.mirrorTo(stateStore, SavedProjectsKey, applicationScope)
// elsewhere: val saved: State<SavedProjectsState> = stateStore.getState(SavedProjectsKey)
```

The mirror is one-way: the processor stays the only writer. For a key persisted with
AppState's DataStore integration (Android only), pass a restore function as well —
`mirrorTo(stateStore, key, scope) { stored -> RestoreSavedProjects(stored) }` — and the
value loaded at start-up is dispatched to the processor as that intent.

The `transformFlow` result is **conflated**: when several inputs change at once only the latest value is
reduced. Use it for the current value of something, not for values that must each be
seen — those stay a plain `Flow` in `observe`, and events stay intents. The design is
described in [docs/proposal-appstate.md](docs/proposal-appstate.md).

### Using the Gradle version catalog

If you use a `libs.versions.toml` catalog, declare a shared version and the artifacts:

```toml
[versions]
kide = "2.5.0"

[libraries]
kide = { module = "org.fuusio.kide:kide", version.ref = "kide" }
kide-navigation = { module = "org.fuusio.kide:kide-navigation", version.ref = "kide" }
kide-clean-architecture = { module = "org.fuusio.kide:kide-clean-architecture", version.ref = "kide" }
kide-koin = { module = "org.fuusio.kide:kide-koin", version.ref = "kide" }
kide-decompose = { module = "org.fuusio.kide:kide-decompose", version.ref = "kide" }
kide-voyager = { module = "org.fuusio.kide:kide-voyager", version.ref = "kide" }
kide-test = { module = "org.fuusio.kide:kide-test", version.ref = "kide" }
kide-clean-architecture-test = { module = "org.fuusio.kide:kide-clean-architecture-test", version.ref = "kide" }
kide-devtools = { module = "org.fuusio.kide:kide-devtools", version.ref = "kide" }
kide-clean-architecture-devtools = { module = "org.fuusio.kide:kide-clean-architecture-devtools", version.ref = "kide" }
```

Then reference them from your build script:

```kotlin
commonMain.dependencies {
    implementation(libs.kide)
    implementation(libs.kide.navigation)
}
commonTest.dependencies {
    implementation(libs.kide.test)
}
```

## Core concepts

Kide's presentation layer is a unidirectional data flow built around one class,
`PresentationProcessor<I, S, E>`:

```mermaid
flowchart TD
    UI[Compose UI] -- dispatch(ViewIntent) --> PP[PresentationProcessor]
    PP -- map() --> Action[Action]
    
    Action -- reduce --> VS[ViewState]
    Action -- async work --> VS
    Action -- sideEffect --> SE[SideEffect]
    
    VS -- collectAsState --> UI
    SE -- collect --> UI
```

- A **`ViewIntent`** describes a user interaction or UI event.
- The processor **maps** each intent to an **`Action`** (or `null` for a no-op).
- Actions either **reduce** the **`ViewState`** (the single source of truth the UI renders),
  or emit one-time **`SideEffect`s** (navigation, toasts, …), or run asynchronous work.

### Execution guarantees

- **No intent is dropped.** Intents are queued and processed sequentially in dispatch order.
- **Deterministic reduction order.** Synchronous actions execute inline on the intent loop.
- **Non-blocking use cases.** An `AsyncAction` runs in its own coroutine; long-running work
  never stalls the intent loop. Executions can be coalesced with a *cancellation key*:
  dispatching an action with the same key cancels the previous, still-running one.
- **No side effect is lost.** Side effects are buffered until a collector attaches and are
  delivered exactly once — including effects emitted during configuration changes.
- **Errors do not kill the processor.** An exception thrown while mapping or executing is
  caught, logged, reported to interceptors (`KideInterceptor.onError`) and to the
  processor's overridable `onError`, and the loop continues with the next intent.

### Advanced Capabilities

*   **ViewState Persistence:** Opt-in, schema-safe state restoration across process death using `kotlinx.serialization`. No custom saver abstractions required!
*   **Interceptors:** Hook into the MVI lifecycle for analytics, logging (`KideLog`), or custom monitoring.
*   **Clean Architecture:** Scale massive apps with structured `UseCaseProcessor`s that can emit domain-state changes directly to your processors.

## Quick start

### 1. Define the contract

```kotlin
data class SearchViewState(
    val query: String = "",
    val results: List<Project> = emptyList(),
    val isLoading: Boolean = false,
) : ViewState

sealed interface SearchIntent : ViewIntent {
    data class UpdateQuery(val query: String) : SearchIntent
    data object TriggerSearch : SearchIntent
}

sealed interface SearchSideEffect : SideEffect {
    data class ShowToast(val message: String) : SearchSideEffect
}
```

### 2. Implement the processor

```kotlin
class SearchProcessor(
    private val searchUseCase: SearchGitHubProjectsUseCase,
) : PresentationProcessor<SearchIntent, SearchViewState, SearchSideEffect>(SearchViewState()) {

    override suspend fun map(intent: SearchIntent): Action<SearchViewState, SearchSideEffect>? =
        when (intent) {
            is SearchIntent.UpdateQuery -> reduce { copy(query = intent.query) }

            SearchIntent.TriggerSearch ->
                if (state.query.isBlank()) {
                    sideEffect { SearchSideEffect.ShowToast("Query cannot be empty") }
                } else {
                    composite(
                        reduce { copy(isLoading = true) },
                        async(cancellationKey = "search") {
                            val result = searchUseCase.execute(state.query)
                            reduce { copy(results = result.getOrDefault(emptyList()), isLoading = false) }
                        },
                    )
                }
        }
}
```

Action builders available in `map()`:

| Builder | Action | Runs |
|---|---|---|
| `reduce { … }` | `ReducerAction` | Inline, synchronous state reduction |
| `sideEffect { … }` | `SideEffectAction` | Inline, constructs a side effect from state |
| `async { … }` / `useCase { … }` | `AsyncAction` | Own coroutine; `reduce { … }` from `AsyncScope` |
| `composite(a, b, …)` | `CompositeAction` | Contained actions sequentially, in order |

### 3. Render the state in Compose

```kotlin
@Composable
fun SearchScreen(ctx: ScreenContext<SearchProcessor>) {
    val state by ctx.processor.states.collectAsStateWithLifecycle()

    CollectSideEffects(ctx.processor) { effect ->
        when (effect) {
            is SearchSideEffect.ShowToast -> /* show it */ Unit
        }
    }

    SearchContent(
        state = state,
        onQueryChange = { ctx.processor.dispatch(SearchIntent.UpdateQuery(it)) },
        onSearch = { ctx.processor.dispatch(SearchIntent.TriggerSearch) },
    )
}
```

`CollectSideEffects` (`kide-navigation`) collects only while the screen is at least
`STARTED`. Effects emitted while the app is in the background stay buffered and are
delivered when it returns, instead of being consumed while nothing is visible.

### 4. Wire up navigation

Each destination is described by a `ScreenNavKey` that links a processor to its screen:

```kotlin
object SearchNavKey : ScreenNavKey<SearchProcessor> {
    override val serialKey = "search"          // stable across releases and R8
    override fun createProcessor(): SearchProcessor = get()  // e.g. from Koin
    override val screen: @Composable (ScreenContext<SearchProcessor>) -> Unit
        get() = { ctx -> SearchScreen(ctx) }
}
```

Register keys at startup (before first composition) and render the nav display:

```kotlin
// Application startup, e.g. from a Feature.initialize():
ScreenNavKeyRegistry.register(SearchNavKey)

// Activity / root composable:
val backStack = rememberAppNavBackStack(HomeNavKey)
AppNavigation(backStack)
```

Navigate with `ctx.navigateTo(DetailsNavKey)`, or `backStack.navigateTo(...)` /
`backStack.pushTo(...)` from outside a screen. Destinations that carry arguments
implement `saveArgs()`/`restoreArgs()`; the back stack — including arguments — survives
process death.

## Hosting and lifecycle

`PresentationProcessor` is a plain `AutoCloseable` class, independent of any UI framework.
A *host* owns its lifetime and calls `close()` exactly once:

- **AndroidX / JetBrains ViewModel** — `ViewModelHost` (`kide-navigation`); used automatically
  by `AppNavigation`, which retains one processor per destination across configuration changes.
- **Decompose** — `InstanceKeeperHost` (`kide-decompose`).
- **Voyager** — `ScreenModelHost` (`kide-voyager`).

## ViewState persistence across process death

Persistence is opt-in per destination and uses plain kotlinx-serialization — no custom
saver abstraction. Mark the state class `@Serializable`, flag ephemera `@Transient`,
and expose the serializer on the nav key:

```kotlin
@Serializable
data class SearchViewState(
    val query: String = "",
    @Transient val results: List<Project> = emptyList(),
    @Transient val isLoading: Boolean = false,
) : ViewState

object SearchNavKey : ScreenNavKey<SearchProcessor> {
    // ...
    override val stateSerializer get() = SearchViewState.serializer()
}
```

The host snapshots `state` lazily — only when the platform saves state, never per emission —
and restores it before first composition after process death (restored state wins;
`setup()` is skipped). Override `PresentationProcessor.onSaveState` to prune snapshots, or
return `null` to skip one. A failed decode (schema change) logs a warning and starts fresh.
Decompose apps get the same behavior via
`retainedProcessor(key, stateKeeper, stateSerializer) { ... }`.

Persist inputs and identity (query text, selected id), not derived data — keep result
lists `@Transient` and re-fetch on restore.

## Interceptors

`KideInterceptor` hooks into the MVI lifecycle for logging, analytics, or debugging:

```kotlin
class LoggingInterceptor : KideInterceptor<SearchIntent, SearchViewState, SearchSideEffect> {
    override fun onIntent(intent: SearchIntent) { /* … */ }
    override fun onStateChanged(oldState: SearchViewState, newState: SearchViewState) { /* … */ }
    override fun onSideEffect(sideEffect: SearchSideEffect) { /* … */ }
    override fun onError(throwable: Throwable, intent: SearchIntent) { /* … */ }
}
```

Pass interceptors to the processor constructor.

## Logging

`KideLog` is a zero-dependency logging facade with severity levels and automatic
class-based tagging. Plug in any backend by assigning a `KideLogger`:

```kotlin
// Android app with Timber:
KideLog.minLevel = if (BuildConfig.DEBUG) LogLevel.Debug else LogLevel.None
KideLog.logger = KideLogger { level, tag, message, throwable ->
    val tree = Timber.tag(tag)
    when (level) {
        LogLevel.Verbose -> tree.v(throwable, message)
        LogLevel.Debug -> tree.d(throwable, message)
        LogLevel.Info -> tree.i(throwable, message)
        LogLevel.Warning -> tree.w(throwable, message)
        LogLevel.Error -> tree.e(throwable, message)
        LogLevel.None -> Unit
    }
}
```

Inside any class, use the lazy, class-tagged extensions — the tag is derived from the
receiver's class name and the message lambda is only evaluated if the entry is logged:

```kotlin
class SearchProcessor : PresentationProcessor<…> {
    fun foo() {
        logD { "Processing…" }              // tag: "SearchProcessor"
        logE(exception) { "Search failed" }
    }
}
```

## Agent-native debugging (kide-devtools)

> 📺 **Watch the demo video:** [See how an AI agent uses the embedded Kide MCP server](https://youtu.be/1ItfzP5UspA)

Classic MVI debug tooling renders a GUI for human eyes. Kide's `kide-devtools` module
additionally targets the entity that increasingly does the debugging: **your AI coding
agent**. Recorders keep a queryable, causally ordered trace of an application's life, and an
embedded MCP server exposes the *running app* as agent tools:

```mermaid
flowchart TD
    Agent[AI Agent\nClaude / Antigravity] <-->|MCP Protocol\nHTTP| MCP[KideMcpServer]

    subgraph Running Application
        MCP <-->|Tools:\nget_trace, get_state,\ndispatch_intent| TB[(TraceBuffer\none causal stream)]
        FR[FlightRecorder] -->|source: Presentation| TB
        UFR[UseCaseFlightRecorder] -->|source: Domain| TB
        FR -.->|Intercepts Intent, Action,\nState, SideEffect, Error| PP[PresentationProcessor]
        UFR -.->|Intercepts Intent,\nState, Error| UC[UseCaseProcessor]
        UI[App UI] -->|dispatch| PP
        PP -->|stateFlow| UI
        PP -->|dispatch| UC
    end
```

**Both layers, one trace.** Give the presentation and domain recorders the same `TraceBuffer`
and a single tap reads end to end:

```
correlationId  source        type            payload
0              Presentation  Intent          ToggleSave(project=…)
0              Presentation  ActionMapped    AsyncAction
0              Domain        Intent          SaveProject(…)      ← the domain half
0              Domain        StateChanged    SavedProjectsState(projects=8)
0              Presentation  StateChanged    SearchViewState(saved=true)
```

Every event produced by one interaction shares a `correlationId`. Nothing passes it by hand —
it rides the coroutine context, so it survives an `AsyncAction`, a
`withContext(Dispatchers.IO)`, and the call into a use case that knows nothing about the UI.
That turns *"why didn't the list update?"* into a question with a mechanical answer: group by
`correlationId` and find the layer where the chain stops.

**Zero-boilerplate setup (default).** Calling `KideMcpServer.start(context)` automatically installs `KideDebug` hooks so every `PresentationProcessor` in the app (including child component processors) gets a `FlightRecorder` and registers itself with the MCP server — no constructor or DI changes required. To merge domain events into the same trace, install `KideDebug` and `UseCaseDebug` with a shared `TraceBuffer` before starting the server:

```kotlin
// Application.onCreate() (debug builds only):
val sharedBuffer = TraceBuffer()                         // one per app merges both layers
KideDebug.install(sharedBuffer = sharedBuffer)           // auto-attaches PresentationProcessors
UseCaseDebug.install(buffer = sharedBuffer)              // auto-attaches UseCaseProcessors (optional)
KideMcpServer.start(context)                             // Android: guarded — refuses unless debuggable
```

**Disabling or scoping automatic hooking in debug builds:**
- **Globally:** `KideMcpServer.start(context, autoAttach = false)` (or `KideDebug.uninstall()` / `UseCaseDebug.uninstall()` at runtime).
- **By filter:** `KideDebug.install(filter = { it !is GestureCanvasProcessor })`.
- **Per processor:** implement the `ExcludeFromHooks` marker interface (e.g. `class PinEntryProcessor : PresentationProcessor<...>(...), ExcludeFromHooks`) so sensitive or high-frequency processors opt out inside their own feature module.
- **Field-level redaction:** pass a `TraceRedactor` to `TraceBuffer(redactor = ...)` or `KideDebug.install(redactor = ...)` (e.g. `TraceRedactor.fields("password", "accessToken", "pin")`) to scrub sensitive fields *before* events enter `TraceBuffer`, live `kide_get_state` snapshots, or exported `TraceTestGenerator` scaffolds. Compose multiple redactors with `+`.
- **Explicit override:** manual `KideDebug.attach("search", processor, recorder)` still works as before and replaces any auto-attached handle for the same processor without duplicates.

**Field-level redaction (`TraceRedactor`).** Excluding an auth screen with `ExcludeFromHooks`
helps, but shared state can still carry sensitive fields (`accessToken`, `password`, `pin`, PII)
into other traced processors. Configure a `TraceRedactor` so values are scrubbed *before*
entering `TraceBuffer`, live `kide_get_state` / `kide_list_processors` responses, or exported
`TraceTestGenerator` scaffolds:

```kotlin
val redactor = TraceRedactor.fields("password", "accessToken", "pin") +
    TraceRedactor { text -> text.replace(Regex("""Bearer\s+[^,)\s]+"""), "Bearer [REDACTED]") }

// Shared buffer (applies to both Presentation and Domain layers):
val sharedBuffer = TraceBuffer(redactor = redactor)
KideDebug.install(sharedBuffer = sharedBuffer)
UseCaseDebug.install(buffer = sharedBuffer)

// Or per-processor buffers:
KideDebug.install(redactor = redactor)
```

`TraceRedactor.fields(...)` is boundary-aware (`"pin"` will not match `"spinning=true"`) and
tracks balanced `(...)`, `[...]`, and `{...}` delimiters so nested objects and collections are
redacted intact. If a custom redactor throws, the error is logged and `"[REDACTION_FAILED]"` is
substituted so unredacted text is never stored.

```
adb forward tcp:8765 tcp:8765
claude mcp add --transport http kide http://localhost:8765/mcp
```

The agent can now call `kide_list_processors`, `kide_get_state`, `kide_get_trace`
(the causal history with previous-state diffs), `kide_dispatch_intent` (inject any
`@Serializable` intent into the live app), and `kide_export_regression_test` — which
turns a recorded bug session into a kotest replay scaffold. Ask *"why is isLoading stuck
on the search screen?"* and the agent reads the trace, correlates it with source, and
reproduces the bug by dispatching the same intents. Replay is sound because Kide's
intent loop is lossless and reduces in dispatch order.

`KideDevToolsInterceptor` complements this with live event *streaming* to a console
server (`KideDevToolsServer`) for watching the app as you use it. The server binds to
loopback only; never start it in release builds.

## Clean Architecture module

`kide-clean-architecture` provides the scaffolding for the domain and adapter layers:
marker interfaces for `Repository`, `Service`, `DataSource`, and `Manager`; base classes
(`AbstractRepository`, `AbstractService`, `AbstractManager`) with a coroutine-dispatcher
`dispatch { }` helper; a `Feature` abstraction for modular app assembly; and an
intent-driven use-case pattern:

```kotlin
data class SavedProjectsState(val projects: List<Project> = emptyList()) : State

sealed interface SavedProjectsIntent : UseCaseIntent<SavedProjectsState>
data class SaveProject(val project: Project) : SavedProjectsIntent

class SavedProjectsProcessor(
    private val repository: ProjectRepository,
) : AbstractUseCaseProcessor<SavedProjectsState, SavedProjectsIntent>(SavedProjectsState()) {

    override suspend fun map(intent: SavedProjectsIntent) {
        when (intent) {
            is SaveProject -> {
                repository.save(intent.project)
                reduce { it.copy(projects = it.projects + intent.project) }
            }
            // Mappings of other intents ...
        }
    }
}
```

The presentation layer talks to `UseCaseProcessor` from `AsyncAction`s and can collect its
`stateFlow` to react to domain-state changes.

## Testing

Kide is built for testing. Processors are plain classes, and the `kide-test` module provides a powerful DSL (powered by [Turbine](https://github.com/cashapp/turbine)) to succinctly test state and side-effect emissions.

```kotlin
Dispatchers.setMain(UnconfinedTestDispatcher())

val processor = SearchProcessor(FakeSearchUseCase())

processor.test {
    dispatch(SearchIntent.UpdateQuery("kotlin"))
    
    expectState { it.query == "kotlin" }
    expectSideEffect { it is SearchSideEffect.ShowToast }
}
```

Domain use cases get the same treatment. The `kide-clean-architecture-test` module ships a
matching `UseCaseProcessor.test { }` DSL for asserting on domain-state emissions:

```kotlin
runTest {
    SavedProjectsProcessor(FakeProjectRepository()).test {
        skipInitialState()
        dispatch(SaveProject(project))
        expectState { state -> assertTrue(project in state.projects) }
    }
}
```

## Building

```
./gradlew build              # compile and test all modules
./gradlew :app:installDebug  # install the sample app
```

Library modules use Kotlin **explicit API** mode (warning level) and the Kotlin Gradle
plugin's **ABI validation**: `./gradlew checkKotlinAbi` verifies the public ABI against
the committed reference dumps and runs as part of `check`; after an intentional API
change, regenerate the dumps with `./gradlew updateKotlinAbi`.

Publishing is configured via the [vanniktech maven-publish plugin](https://github.com/vanniktech/gradle-maven-publish-plugin)
with coordinates `org.fuusio.kide:<module>` (see `gradle.properties`). The experimental
`kide-appstate` and `kide-clean-architecture-appstate` modules are excluded from that
unless `-Pkide.publishExperimental` is passed; they are released together from
`kide-appstate-<version>` tags.

## For AI agents

Kide ships first-class instructions for AI coding agents.

*   **Working on this repo**:
[AGENTS.md](AGENTS.md). 

*   **Building an app with Kide**: install the agent skill from
[`skills/kide/`](skills/kide/SKILL.md) (SKILL.md + reference.md — Claude Code:
`/plugin` or copy the directory into `.claude/skills/`). 

*   **Debugging support**: Debug builds can additionally
expose the running app to agents via the MCP agent port (see *Agent-native debugging*).

## Sample application

The `app` module is a complete Android application built with Kide: feature modules with
their own Koin modules and nav keys, Room and DataStore data sources, a GitHub project
search, and MVI processors for every screen. It is the best reference for how the
pieces fit together.

### Screenshots

<p align="center">
  <img src="images/Screenshot_Landing_Screen.png" width="18%" />
  <img src="images/Screenshot_Search_Projects.png" width="18%" />
  <img src="images/Screenshot_Saved_Libraries.png" width="18%" />
  <img src="images/Screenshot_Navigation_Drawer.png" width="18%" />
  <img src="images/Screenshot_Settings.png" width="18%" />
</p>

## Built with Kide: the Fuusio app

[![Get it on Google Play](https://img.shields.io/badge/Google_Play-Fuusio-414141?logo=googleplay&logoColor=white)](https://play.google.com/store/apps/details?id=org.fuusio.app)

The sample app shows how the pieces fit; **[Fuusio](https://play.google.com/store/apps/details?id=org.fuusio.app)**
shows what they can carry. Fuusio is a full-blown, production Android app built on Kide and
published on Google Play. It packs into one offline-first app what usually lives in several:
a catalogue of 50+ utility tools across ten categories, a runtime for sandboxed web applets,
a personal database of structured records (notes, todos, contacts, and any record type you
define), a dashboard with an Omnibar for instant calculation, conversion, search, and quick
capture, eight classic offline games, and an embedded AI agent — bring your own API key from
Anthropic, Google, OpenAI, or DeepSeek — that can build new applets, tools, and record types
from a plain-language description, with everything it makes staying on the device.

### From first commit to Google Play in under three months

Fuusio went from its first commit in June 2026 to a published Play Store release in less than
three months, developed by a single developer working with AI coding agents. The codebase
that shipped contains roughly 1,700 Kotlin files, close to a hundred `PresentationProcessor`s,
over ninety `ScreenNavKey` destinations, and more than 260 test files — a scope that would
normally take a team considerably longer to build and stabilise.

Kide is a big part of why that pace was sustainable:

*   **One shape for every screen.** Each of Fuusio's ~90 destinations is a `ScreenNavKey`, a
    `PresentationProcessor`, and a Compose screen. Once the agent had seen a handful, it could
    add new ones correctly and without drift — the strict MVI contract leaves little room for
    creative interpretation, which is exactly what you want from a code generator.
*   **Agent-first instructions.** The [Kide skill](skills/kide/SKILL.md) gave the coding agent
    the architecture, the conventions, and the action builders up front, so features were
    generated in the idiomatic form on the first attempt rather than after review rounds.
*   **Agent-native debugging.** With `kide-devtools` in debug builds, the agent could connect
    to the running app through the MCP port, read the causal trace, dispatch intents into the
    emulator, and turn a reproduced bug into a regression test — closing bug loops in minutes
    instead of hours of manual reproduction.
*   **Execution guarantees that hold under generated code.** Lossless intent queues,
    deterministic reduction, exactly-once side effects, and a guarded intent loop meant that
    the inevitable mistakes in generated code surfaced as logged errors and failing tests, not
    as dropped events or crashes in the field.
*   **Modular assembly.** Fuusio's tools, applets, games, database, and agent are separate
    modules that register their own Koin modules and nav keys through Kide's `Feature`
    abstraction, so the app could grow feature by feature without a central navigation graph
    to keep in sync.

Fuusio is the proof point for Kide's thesis: an architecture designed to be understood, generated,
and debugged by AI agents lets a very small team ship a large, reliable app in a very short time.

**[Get Fuusio on Google Play →](https://play.google.com/store/apps/details?id=org.fuusio.app)**

## Also built with Kide: Block Theory

[![Get it on Google Play](https://img.shields.io/badge/Google_Play-Block_Theory-414141?logo=googleplay&logoColor=white)](https://play.google.com/store/apps/details?id=org.fuusio.kolo)

**[Block Theory](https://play.google.com/store/apps/details?id=org.fuusio.kolo)** is the second
app developed on Kide and published on Google Play. It is a collection of ten original puzzle
games — String Theory, Fuusio, PXL8, Annihilation, Sort Algorithm, Space Ranger, BLOX, Fold,
Echo and Impulse — with 1,000 handcrafted puzzles between them, a Daily Mix of three puzzles a
day, and no ads, in-app purchases, or data collection.

Where Fuusio shows Kide carrying a large utility app, Block Theory shows the same architecture
in a very different kind of product: a Kotlin Multiplatform game collection whose shared module
targets Android, iOS, and desktop.

*   **One contract per game.** Each of the ten games is a `ScreenNavKey`, a
    `PresentationProcessor`, and a Compose screen with its own `ViewState`, intents, and side
    effects. Moves, undo, hints, and autoplay are all plain intents reduced deterministically,
    which makes every game rule testable without a UI.
*   **Features that assemble themselves.** The games, the home screen, the menu, the guides,
    and the About page are separate Kide `Feature`s that register their own Koin modules and
    nav keys, so a new game is added without touching a central navigation graph.
*   **Clean Architecture throughout.** Progress, settings, and the Daily Mix reach the
    processors as `UseCaseFunction`s from `kide-clean-architecture`, keeping game logic, storage,
    and UI independently replaceable across platforms.

Block Theory is built on `kide`, `kide-navigation`, `kide-clean-architecture`, and `kide-koin`.

**[Get Block Theory on Google Play →](https://play.google.com/store/apps/details?id=org.fuusio.kolo)**

## License

The Kide library is licensed under the [Apache License, Version 2.0](https://opensource.org/license/apache-2-0).
See the LICENSE file for details.

## Support my Open Source projects

[![ko-fi](https://ko-fi.com/img/githubbutton_sm.svg)](https://ko-fi.com/K7E224O35X)
