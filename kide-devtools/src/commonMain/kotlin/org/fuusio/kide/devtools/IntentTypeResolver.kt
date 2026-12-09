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

import org.fuusio.kide.presentation.PresentationProcessor

internal class ResolvedIntentType(
    val className: String,
    val typeCheck: (Any) -> Boolean,
)

/**
 * Best-effort resolution of a [PresentationProcessor]'s `I : ViewIntent` type parameter for
 * auto-attached handles where `I` was not captured via a `reified` call site.
 */
internal expect fun resolveIntentType(processor: PresentationProcessor<*, *, *>): ResolvedIntentType
