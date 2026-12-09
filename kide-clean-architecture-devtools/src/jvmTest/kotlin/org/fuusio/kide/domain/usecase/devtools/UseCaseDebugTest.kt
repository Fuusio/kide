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

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.fuusio.kide.devtools.KideDebug
import org.fuusio.kide.devtools.TraceBuffer
import org.fuusio.kide.devtools.TraceEventSource
import org.fuusio.kide.devtools.TraceEventType
import org.fuusio.kide.domain.entity.State
import org.fuusio.kide.domain.usecase.AbstractUseCaseProcessor
import org.fuusio.kide.domain.usecase.UseCaseIntent
import org.fuusio.kide.presentation.Action
import org.fuusio.kide.presentation.ExcludeFromHooks
import org.fuusio.kide.presentation.PresentationProcessor
import org.fuusio.kide.presentation.SideEffect
import org.fuusio.kide.presentation.ViewIntent
import org.fuusio.kide.presentation.ViewState
import org.fuusio.kide.presentation.useCase

private data class CounterDomainState(val total: Int = 0) : State

private sealed interface CounterDomainIntent : UseCaseIntent<CounterDomainState> {
    data object AddOne : CounterDomainIntent
}

private open class CounterUseCaseProcessor :
    AbstractUseCaseProcessor<CounterDomainState, CounterDomainIntent>(CounterDomainState()) {
    override suspend fun map(intent: CounterDomainIntent) = when (intent) {
        CounterDomainIntent.AddOne -> reduce { it.copy(total = it.total + 1) }
    }
}

private class ExcludedDomainProcessor : CounterUseCaseProcessor(), ExcludeFromHooks

private sealed interface AutoDebugScreenIntent : ViewIntent {
    data object TapAdd : AutoDebugScreenIntent
}

private data class AutoDebugScreenState(val shownTotal: Int = 0) : ViewState
private sealed interface AutoDebugScreenEffect : SideEffect

private class AutoDebugScreenProcessor(
    private val useCaseProcessor: CounterUseCaseProcessor,
) : PresentationProcessor<AutoDebugScreenIntent, AutoDebugScreenState, AutoDebugScreenEffect>(AutoDebugScreenState()) {
    override suspend fun map(intent: AutoDebugScreenIntent): Action<AutoDebugScreenState, AutoDebugScreenEffect> = when (intent) {
        AutoDebugScreenIntent.TapAdd -> useCase {
            useCaseProcessor.dispatch(CounterDomainIntent.AddOne)
            reduce { copy(shownTotal = useCaseProcessor.state.total) }
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class UseCaseDebugTest : DescribeSpec({

    beforeSpec { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    afterSpec { Dispatchers.resetMain() }

    afterTest {
        UseCaseDebug.uninstall()
        KideDebug.uninstall()
        KideDebug.handles().keys.forEach { KideDebug.detach(it) }
    }

    describe("UseCaseDebug.install") {

        it("correlates presentation and domain events in a shared buffer with zero constructor wiring") {
            val sharedBuffer = TraceBuffer()
            KideDebug.install(sharedBuffer = sharedBuffer)
            UseCaseDebug.install(buffer = sharedBuffer)
            UseCaseDebug.isInstalled shouldBe true

            val domain = CounterUseCaseProcessor()
            val screen = AutoDebugScreenProcessor(domain)

            screen.dispatch(AutoDebugScreenIntent.TapAdd)

            val events = sharedBuffer.events
            val presentationEvents = events.filter { it.source == TraceEventSource.Presentation }
            val domainEvents = events.filter { it.source == TraceEventSource.Domain }

            presentationEvents.shouldNotBeEmpty()
            domainEvents.shouldNotBeEmpty()

            val intentCorrelationId = presentationEvents.first { it.type == TraceEventType.Intent }.correlationId
            domainEvents.all { it.correlationId == intentCorrelationId } shouldBe true
            domainEvents.any { it.type == TraceEventType.StateChanged } shouldBe true

            screen.close()
        }

        it("respects filter, ExcludeFromHooks, and uninstall") {
            val buffer = TraceBuffer()
            UseCaseDebug.install(buffer = buffer, filter = { it !is ExcludedDomainProcessor })

            val excluded = ExcludedDomainProcessor()
            excluded.dispatch(CounterDomainIntent.AddOne)
            buffer.events.isEmpty() shouldBe true

            UseCaseDebug.uninstall()
            UseCaseDebug.isInstalled shouldBe false

            val normal = CounterUseCaseProcessor()
            normal.dispatch(CounterDomainIntent.AddOne)
            buffer.events.isEmpty() shouldBe true
        }
    }
})
