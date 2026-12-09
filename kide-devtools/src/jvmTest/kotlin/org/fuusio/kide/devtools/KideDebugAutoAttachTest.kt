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

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.net.ServerSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.fuusio.kide.devtools.mcp.KideMcpServer
import org.fuusio.kide.presentation.Action
import org.fuusio.kide.presentation.ExcludeFromHooks
import org.fuusio.kide.presentation.PresentationProcessor
import org.fuusio.kide.presentation.SideEffect
import org.fuusio.kide.presentation.ViewIntent
import org.fuusio.kide.presentation.ViewState
import org.fuusio.kide.presentation.reduce

private sealed interface AutoCounterIntent : ViewIntent {
    data object Increment : AutoCounterIntent
}

private sealed interface OtherIntent : ViewIntent {
    data object Ping : OtherIntent
}

private data class AutoCounterState(val count: Int = 0) : ViewState

private sealed interface AutoCounterEffect : SideEffect

private open class AutoCounterProcessor :
    PresentationProcessor<AutoCounterIntent, AutoCounterState, AutoCounterEffect>(AutoCounterState()) {
    override suspend fun map(intent: AutoCounterIntent): Action<AutoCounterState, AutoCounterEffect> =
        when (intent) {
            AutoCounterIntent.Increment -> reduce { copy(count = count + 1) }
        }
}

private abstract class BaseGenericProcessor<I : ViewIntent> :
    PresentationProcessor<I, AutoCounterState, AutoCounterEffect>(AutoCounterState())

private class DerivedGenericProcessor : BaseGenericProcessor<AutoCounterIntent>() {
    override suspend fun map(intent: AutoCounterIntent): Action<AutoCounterState, AutoCounterEffect> =
        when (intent) {
            AutoCounterIntent.Increment -> reduce { copy(count = count + 1) }
        }
}

private class SecretPinProcessor : AutoCounterProcessor(), ExcludeFromHooks

private fun freeEphemeralPort(): Int = ServerSocket(0).use { it.localPort }

@OptIn(ExperimentalCoroutinesApi::class)
class KideDebugAutoAttachTest : DescribeSpec({

    beforeSpec { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    afterSpec { Dispatchers.resetMain() }

    afterTest {
        KideMcpServer.stop()
        KideDebug.uninstall()
        KideDebug.handles().keys.forEach { KideDebug.detach(it) }
    }

    describe("KideDebug.install") {

        it("auto-attaches processors with derived names, resolved intent types, and live tracing") {
            KideDebug.install()
            KideDebug.isInstalled shouldBe true

            val processor = AutoCounterProcessor()
            val handle = KideDebug.handle("autoCounter").shouldNotBeNull()
            handle.intentClassName shouldBe AutoCounterIntent::class.qualifiedName
            handle.isClosed shouldBe false

            handle.dispatch(AutoCounterIntent.Increment)
            processor.state shouldBe AutoCounterState(count = 1)
            handle.recorder.events.map { it.type } shouldContain TraceEventType.StateChanged

            shouldThrow<IllegalArgumentException> {
                handle.dispatch(OtherIntent.Ping)
            }

            processor.close()
            handle.isClosed shouldBe true
        }

        it("resolves intent type through intermediate generic base classes") {
            KideDebug.install()
            val processor = DerivedGenericProcessor()
            val handle = KideDebug.handle("derivedGeneric").shouldNotBeNull()
            handle.intentClassName shouldBe AutoCounterIntent::class.qualifiedName

            handle.dispatch(AutoCounterIntent.Increment)
            processor.state shouldBe AutoCounterState(count = 1)
            processor.close()
        }

        it("disambiguates multiple live instances and reuses names after close") {
            KideDebug.install()
            val first = AutoCounterProcessor()
            val second = AutoCounterProcessor()

            KideDebug.handle("autoCounter").shouldNotBeNull()
            KideDebug.handle("autoCounter#2").shouldNotBeNull()

            first.close()
            val third = AutoCounterProcessor()
            KideDebug.handle("autoCounter")?.isClosed shouldBe false

            second.close()
            third.close()
        }

        it("respects both filter predicate and ExcludeFromHooks") {
            KideDebug.install(filter = { it !is DerivedGenericProcessor })

            val kept = AutoCounterProcessor()
            val filtered = DerivedGenericProcessor()
            val excluded = SecretPinProcessor()

            KideDebug.handle("autoCounter").shouldNotBeNull()
            KideDebug.handle("derivedGeneric").shouldBeNull()
            KideDebug.handle("secretPin").shouldBeNull()

            kept.close()
            filtered.close()
            excluded.close()
        }

        it("evicts closed auto-attached handles according to maxClosedHandles") {
            KideDebug.install(maxClosedHandles = 0)
            val immediate = AutoCounterProcessor()
            KideDebug.handle("autoCounter").shouldNotBeNull()
            immediate.close()
            KideDebug.handle("autoCounter").shouldBeNull()

            KideDebug.install(
                maxClosedHandles = 2,
                nameProvider = object : (PresentationProcessor<*, *, *>) -> String {
                    private var idx = 0
                    override fun invoke(p: PresentationProcessor<*, *, *>): String = "p${++idx}"
                },
            )
            val p1 = AutoCounterProcessor()
            val p2 = AutoCounterProcessor()
            val p3 = AutoCounterProcessor()
            p1.close()
            p2.close()
            p3.close()

            KideDebug.handles().values.filter { it.isClosed } shouldHaveSize 2
            KideDebug.handle("p1").shouldBeNull()
            KideDebug.handle("p2").shouldNotBeNull()
            KideDebug.handle("p3").shouldNotBeNull()
        }

        it("lets explicit KideDebug.attach replace an auto-attached handle without duplicates") {
            KideDebug.install()
            val processor = AutoCounterProcessor()
            KideDebug.handle("autoCounter").shouldNotBeNull()

            val customRecorder = FlightRecorder<AutoCounterIntent, AutoCounterState, AutoCounterEffect>()
            KideDebug.attach("customSearch", processor, customRecorder)

            KideDebug.handle("autoCounter").shouldBeNull()
            KideDebug.handle("customSearch").shouldNotBeNull()
            KideDebug.handles().size shouldBe 1

            processor.close()
        }

        it("stops auto-attaching after uninstall") {
            KideDebug.install()
            KideDebug.uninstall()
            KideDebug.isInstalled shouldBe false

            val processor = AutoCounterProcessor()
            KideDebug.handles().isEmpty() shouldBe true
            processor.close()
        }
    }

    describe("KideMcpServer autoAttach integration") {

        it("enables auto-attach by default and cleans up on stop") {
            val port = freeEphemeralPort()
            KideMcpServer.start(port) shouldBe true
            KideDebug.isInstalled shouldBe true

            val processor = AutoCounterProcessor()
            KideDebug.handle("autoCounter").shouldNotBeNull()
            processor.close()

            KideMcpServer.stop()
            KideDebug.isInstalled shouldBe false
        }

        it("allows disabling auto-attach in debug mode via autoAttach = false") {
            val port = freeEphemeralPort()
            KideMcpServer.start(port, autoAttach = false) shouldBe true
            KideDebug.isInstalled shouldBe false

            val processor = AutoCounterProcessor()
            KideDebug.handles().isEmpty() shouldBe true
            processor.close()
        }

        it("preserves a custom KideDebug.install across start and stop") {
            KideDebug.install(filter = { false })
            val port = freeEphemeralPort()
            KideMcpServer.start(port) shouldBe true

            // Custom filter must still be in effect (not overwritten by server's default install)
            val processor = AutoCounterProcessor()
            KideDebug.handles().isEmpty() shouldBe true
            processor.close()

            KideMcpServer.stop()
            // Custom installation remains installed after server stops
            KideDebug.isInstalled shouldBe true
        }
    }
})
