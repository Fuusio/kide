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

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.withContext
import org.fuusio.kide.domain.entity.State
import org.fuusio.kide.presentation.ExcludeFromHooks
import org.fuusio.kide.presentation.TraceContext

private data class HookDomainState(val value: Int = 0) : State

private sealed interface HookDomainIntent : UseCaseIntent<HookDomainState> {
    data object Bump : HookDomainIntent
    data object Crash : HookDomainIntent
}

private open class HookedUseCaseProcessor(
    interceptors: List<UseCaseInterceptor<HookDomainState, HookDomainIntent>> = emptyList(),
) : AbstractUseCaseProcessor<HookDomainState, HookDomainIntent>(
    initialState = HookDomainState(),
    interceptors = interceptors,
) {
    override suspend fun map(intent: HookDomainIntent) = when (intent) {
        HookDomainIntent.Bump -> reduce { it.copy(value = it.value + 1) }
        HookDomainIntent.Crash -> error("domain boom")
    }
}

private class ExcludedUseCaseProcessor : HookedUseCaseProcessor(), ExcludeFromHooks

class UseCaseHooksTest : DescribeSpec({

    afterTest { UseCaseHooks.clear() }

    describe("UseCaseHooks") {

        it("attaches interceptors from registered hooks and propagates TraceContext") {
            val events = mutableListOf<String>()
            UseCaseHooks.register(
                object : UseCaseLifecycleHook {
                    override fun <S : State, I : UseCaseIntent<S>> onCreated(
                        processor: UseCaseProcessor<S, I>,
                    ): List<UseCaseInterceptor<S, I>> = listOf(
                        object : UseCaseInterceptor<S, I> {
                            override fun onIntent(intent: I, context: TraceContext?) {
                                events += "intent:${intent::class.simpleName}:${context?.correlationId}"
                            }
                            override fun onStateChanged(oldState: S, newState: S, context: TraceContext?) {
                                events += "state:$newState:${context?.correlationId}"
                            }
                            override fun onError(throwable: Throwable, intent: I, context: TraceContext?) {
                                events += "error:${throwable.message}:${context?.correlationId}"
                            }
                        },
                    )
                },
            )

            val processor = HookedUseCaseProcessor()
            withContext(TraceContext(correlationId = 42L)) {
                processor.dispatch(HookDomainIntent.Bump)
                shouldThrow<IllegalStateException> {
                    processor.dispatch(HookDomainIntent.Crash)
                }
            }

            events shouldContainExactly listOf(
                "intent:Bump:42",
                "state:HookDomainState(value=1):42",
                "intent:Crash:42",
                "error:domain boom:42",
            )
        }

        it("skips processors implementing ExcludeFromHooks") {
            var called = false
            UseCaseHooks.register(
                object : UseCaseLifecycleHook {
                    override fun <S : State, I : UseCaseIntent<S>> onCreated(
                        processor: UseCaseProcessor<S, I>,
                    ): List<UseCaseInterceptor<S, I>> {
                        called = true
                        return emptyList()
                    }
                },
            )

            val processor = ExcludedUseCaseProcessor()
            processor.dispatch(HookDomainIntent.Bump)
            called shouldBe false
            processor.state shouldBe HookDomainState(value = 1)
        }

        it("ignores throwing hooks without breaking construction") {
            UseCaseHooks.register(
                object : UseCaseLifecycleHook {
                    override fun <S : State, I : UseCaseIntent<S>> onCreated(
                        processor: UseCaseProcessor<S, I>,
                    ): List<UseCaseInterceptor<S, I>> = error("hook failure")
                },
            )

            val processor = HookedUseCaseProcessor()
            processor.dispatch(HookDomainIntent.Bump)
            processor.state shouldBe HookDomainState(value = 1)
        }
    }
})
