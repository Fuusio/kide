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

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain

private sealed interface HookIntent : ViewIntent {
    data object Increment : HookIntent
    data object EmitPing : HookIntent
    data object Fail : HookIntent
}

private data class HookState(val count: Int = 0) : ViewState

private sealed interface HookEffect : SideEffect {
    data object Ping : HookEffect
}

private open class HookedProcessor(
    interceptors: List<KideInterceptor<HookIntent, HookState, HookEffect>> = emptyList(),
) : PresentationProcessor<HookIntent, HookState, HookEffect>(
    initialState = HookState(),
    interceptors = interceptors,
) {
    override suspend fun map(intent: HookIntent): Action<HookState, HookEffect> = when (intent) {
        HookIntent.Increment -> reduce { copy(count = count + 1) }
        HookIntent.EmitPing -> sideEffect { HookEffect.Ping }
        HookIntent.Fail -> reduce { error("boom") }
    }
}

private class ExcludedProcessor(
    interceptors: List<KideInterceptor<HookIntent, HookState, HookEffect>> = emptyList(),
) : HookedProcessor(interceptors), ExcludeFromHooks

@OptIn(ExperimentalCoroutinesApi::class)
class KideHooksTest : DescribeSpec({

    beforeSpec { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    afterSpec { Dispatchers.resetMain() }
    afterTest { KideHooks.clear() }

    describe("KideHooks") {

        it("attaches interceptors from registered hooks and notifies on close") {
            val events = mutableListOf<String>()
            val closed = mutableListOf<PresentationProcessor<*, *, *>>()

            val hook = object : ProcessorLifecycleHook {
                override fun <I : ViewIntent, S : ViewState, E : SideEffect> onCreated(
                    processor: PresentationProcessor<I, S, E>,
                ): List<KideInterceptor<I, S, E>> = listOf(
                    object : KideInterceptor<I, S, E> {
                        override fun onIntent(intent: I, context: TraceContext?) {
                            events += "hook:intent:${intent::class.simpleName}:${context != null}"
                        }
                        override fun onStateChanged(oldState: S, newState: S, context: TraceContext?) {
                            events += "hook:state:$newState:${context != null}"
                        }
                        override fun onSideEffect(sideEffect: E, context: TraceContext?) {
                            events += "hook:effect:${sideEffect::class.simpleName}:${context != null}"
                        }
                        override fun onError(throwable: Throwable, intent: I, context: TraceContext?) {
                            events += "hook:error:${throwable.message}:${context != null}"
                        }
                    },
                )

                override fun onClosed(processor: PresentationProcessor<*, *, *>) {
                    closed += processor
                }
            }

            KideHooks.register(hook)
            // Idempotent registration should not double-attach
            KideHooks.register(hook)

            val explicitInterceptor = object : KideInterceptor<HookIntent, HookState, HookEffect> {
                override fun onIntent(intent: HookIntent, context: TraceContext?) {
                    events += "explicit:intent:${intent::class.simpleName}"
                }
            }

            val processor = HookedProcessor(interceptors = listOf(explicitInterceptor))
            processor.dispatch(HookIntent.Increment)
            processor.dispatch(HookIntent.EmitPing)
            processor.dispatch(HookIntent.Fail)
            processor.close()
            // Second close is a no-op and must not double-notify
            processor.close()

            events shouldContainExactly listOf(
                "explicit:intent:Increment",
                "hook:intent:Increment:true",
                "hook:state:HookState(count=1):true",
                "explicit:intent:EmitPing",
                "hook:intent:EmitPing:true",
                "hook:effect:Ping:true",
                "explicit:intent:Fail",
                "hook:intent:Fail:true",
                "hook:error:boom:true",
            )
            closed shouldContainExactly listOf(processor)
        }

        it("skips processors implementing ExcludeFromHooks while preserving explicit interceptors") {
            var hookCalled = false
            var explicitCalled = false

            KideHooks.register(
                object : ProcessorLifecycleHook {
                    override fun <I : ViewIntent, S : ViewState, E : SideEffect> onCreated(
                        processor: PresentationProcessor<I, S, E>,
                    ): List<KideInterceptor<I, S, E>> {
                        hookCalled = true
                        return emptyList()
                    }
                    override fun onClosed(processor: PresentationProcessor<*, *, *>) {
                        hookCalled = true
                    }
                },
            )

            val processor = ExcludedProcessor(
                interceptors = listOf(
                    object : KideInterceptor<HookIntent, HookState, HookEffect> {
                        override fun onIntent(intent: HookIntent, context: TraceContext?) {
                            explicitCalled = true
                        }
                    },
                ),
            )
            processor.dispatch(HookIntent.Increment)
            processor.close()

            hookCalled shouldBe false
            explicitCalled shouldBe true
            processor.state shouldBe HookState(count = 1)
        }

        it("isolates processor construction and close from throwing hooks") {
            KideHooks.register(
                object : ProcessorLifecycleHook {
                    override fun <I : ViewIntent, S : ViewState, E : SideEffect> onCreated(
                        processor: PresentationProcessor<I, S, E>,
                    ): List<KideInterceptor<I, S, E>> = error("broken onCreated")

                    override fun onClosed(processor: PresentationProcessor<*, *, *>) {
                        error("broken onClosed")
                    }
                },
            )

            val processor = HookedProcessor()
            processor.dispatch(HookIntent.Increment)
            processor.state shouldBe HookState(count = 1)
            processor.close()
            processor.isClosed shouldBe true
        }

        it("stops notifying after unregister") {
            var count = 0
            val hook = object : ProcessorLifecycleHook {
                override fun <I : ViewIntent, S : ViewState, E : SideEffect> onCreated(
                    processor: PresentationProcessor<I, S, E>,
                ): List<KideInterceptor<I, S, E>> {
                    count++
                    return emptyList()
                }
            }

            KideHooks.register(hook)
            HookedProcessor().close()
            count shouldBe 1

            KideHooks.unregister(hook)
            KideHooks.isEmpty shouldBe true
            HookedProcessor().close()
            count shouldBe 1
        }
    }
})
