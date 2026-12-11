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

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.fuusio.kide.presentation.Action
import org.fuusio.kide.presentation.PresentationProcessor
import org.fuusio.kide.presentation.SideEffect
import org.fuusio.kide.presentation.ViewIntent
import org.fuusio.kide.presentation.ViewState
import org.fuusio.kide.presentation.reduce

private sealed interface RedactIntent : ViewIntent {
    data class SetCredentials(val email: String, val accessToken: String) : RedactIntent
}

private data class RedactState(
    val email: String = "",
    val accessToken: String = "",
    val spinning: Boolean = false,
) : ViewState

private sealed interface RedactEffect : SideEffect

private class RedactProcessor :
    PresentationProcessor<RedactIntent, RedactState, RedactEffect>(RedactState()) {
    override suspend fun map(intent: RedactIntent): Action<RedactState, RedactEffect> =
        when (intent) {
            is RedactIntent.SetCredentials -> reduce {
                copy(email = intent.email, accessToken = intent.accessToken, spinning = true)
            }
        }
}

@OptIn(ExperimentalCoroutinesApi::class)
class TraceRedactorTest : DescribeSpec({

    beforeSpec { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    afterSpec { Dispatchers.resetMain() }

    afterTest {
        KideDebug.uninstall()
        KideDebug.handles().keys.forEach { KideDebug.detach(it) }
    }

    describe("TraceRedactor.fields") {

        it("redacts flat data-class fields while respecting field-name boundaries") {
            val redactor = TraceRedactor.fields("pin", "accessToken")
            val input = "SessionState(spinning=true, pin=9876, accessToken=secret-jwt-123, shipping=free)"

            redactor.redact(input) shouldBe
                "SessionState(spinning=true, pin=[REDACTED], accessToken=[REDACTED], shipping=free)"
        }

        it("redacts nested data classes, lists, and maps as a whole without leaking inner fields") {
            val redactor = TraceRedactor.fields("credentials", "tokens", "headers")
            val input = "State(credentials=Creds(pin=1234, salt=xyz), tokens=[t1, t2], headers={Auth=Bearer abc}, ok=true)"

            redactor.redact(input) shouldBe
                "State(credentials=[REDACTED], tokens=[REDACTED], headers=[REDACTED], ok=true)"
        }

        it("supports case sensitivity toggle and custom replacement") {
            val insensitive = TraceRedactor.fields("token", replacement = "***")
            insensitive.redact("State(Token=abc)") shouldBe "State(Token=***)"

            val sensitive = TraceRedactor.fields("token", replacement = "***", ignoreCase = false)
            sensitive.redact("State(Token=abc, token=def)") shouldBe "State(Token=abc, token=***)"
        }

        it("returns None when no non-blank field names are supplied") {
            TraceRedactor.fields() shouldBe TraceRedactor.None
            TraceRedactor.fields("", "   ") shouldBe TraceRedactor.None
        }

        it("composes multiple redactors with plus") {
            val bearerRegex = Regex("""Bearer\s+[^,)\s]+""")
            val combined = TraceRedactor.fields("password") +
                TraceRedactor { it.replace(bearerRegex, "Bearer [REDACTED]") }

            val input = "Req(password=hunter2, header=Bearer topsecret.jwt)"
            combined.redact(input) shouldBe "Req(password=[REDACTED], header=Bearer [REDACTED])"
        }
    }

    describe("TraceBuffer redaction") {

        it("scrubs payload and previousState before storing events") {
            val buffer = TraceBuffer(redactor = TraceRedactor.fields("accessToken"))
            buffer.record(
                type = TraceEventType.StateChanged,
                payload = "RedactState(email=a@b.com, accessToken=new-secret, spinning=true)",
                previousState = "RedactState(email=a@b.com, accessToken=old-secret, spinning=false)",
            )

            val event = buffer.events.single()
            event.payload shouldNotContain "new-secret"
            event.payload shouldContain "accessToken=[REDACTED]"
            event.previousState.shouldNotBeNull() shouldNotContain "old-secret"
            event.previousState shouldContain "accessToken=[REDACTED]"
            buffer.toJson() shouldNotContain "secret"
        }

        it("substitutes a failure placeholder if a custom redactor throws instead of leaking raw text") {
            val broken = TraceRedactor { error("redactor crashed") }
            val buffer = TraceBuffer(redactor = broken)

            buffer.record(
                type = TraceEventType.Intent,
                payload = "Login(password=super-secret)",
            )

            val event = buffer.events.single()
            event.payload shouldBe TraceBuffer.REDACTION_FAILED_PLACEHOLDER
            event.payload shouldNotContain "super-secret"
        }
    }

    describe("KideDebug & TraceTestGenerator end-to-end redaction") {

        it("scrubs retained traces, currentState, and exported regression-test scaffolds") {
            val secret = "eyJhbGciOiJIUzI1NiJ9.supersecret"
            KideDebug.install(redactor = TraceRedactor.fields("accessToken"))

            val processor = RedactProcessor()
            processor.dispatch(RedactIntent.SetCredentials(email = "alice@example.com", accessToken = secret))

            val handle = KideDebug.handle("redact").shouldNotBeNull()

            // Live state snapshot (kide_get_state / kide_list_processors)
            val currentState = handle.currentState()
            currentState shouldNotContain secret
            currentState shouldContain "accessToken=[REDACTED]"
            currentState shouldContain "email=alice@example.com"
            currentState shouldContain "spinning=true"

            // Retained trace JSON (kide_get_trace)
            val traceJson = handle.recorder.toJson()
            traceJson shouldNotContain secret
            traceJson shouldContain "accessToken=[REDACTED]"

            // Exported regression-test scaffold (kide_export_regression_test)
            val scaffold = TraceTestGenerator.generate(handle)
            scaffold shouldNotContain secret
            scaffold shouldContain "accessToken=[REDACTED]"

            processor.close()
        }

        it("applies a sharedBuffer's redactor to currentState automatically") {
            val secret = "shared-secret-token"
            val shared = TraceBuffer(redactor = TraceRedactor.fields("accessToken"))
            KideDebug.install(sharedBuffer = shared)

            val processor = RedactProcessor()
            processor.dispatch(RedactIntent.SetCredentials(email = "bob@example.com", accessToken = secret))

            val handle = KideDebug.handle("redact").shouldNotBeNull()
            handle.currentState() shouldNotContain secret
            handle.currentState() shouldContain "accessToken=[REDACTED]"
            shared.toJson() shouldNotContain secret

            processor.close()
        }
    }
})
