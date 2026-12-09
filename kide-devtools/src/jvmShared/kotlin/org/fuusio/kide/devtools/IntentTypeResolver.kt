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

import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.TypeVariable
import org.fuusio.kide.presentation.PresentationProcessor
import org.fuusio.kide.presentation.ViewIntent

internal actual fun resolveIntentType(processor: PresentationProcessor<*, *, *>): ResolvedIntentType {
    val resolvedClass = findIntentClass(processor.javaClass)
    return if (resolvedClass != null) {
        ResolvedIntentType(
            className = resolvedClass.kotlin.qualifiedName ?: resolvedClass.name,
            typeCheck = { intent -> resolvedClass.isInstance(intent) },
        )
    } else {
        ResolvedIntentType(
            className = ViewIntent::class.qualifiedName ?: "org.fuusio.kide.presentation.ViewIntent",
            typeCheck = { intent -> intent is ViewIntent },
        )
    }
}

private fun findIntentClass(startClass: Class<*>): Class<*>? {
    val typeArgs = mutableMapOf<TypeVariable<*>, Type>()
    var current: Class<*>? = startClass

    while (current != null && current != Any::class.java) {
        val genericSuper = current.genericSuperclass
        if (genericSuper is ParameterizedType) {
            val raw = genericSuper.rawType as? Class<*> ?: return null
            val params = raw.typeParameters
            val args = genericSuper.actualTypeArguments
            val resolvedArgs = Array<Type>(args.size) { index ->
                val arg = args[index]
                if (arg is TypeVariable<*>) typeArgs[arg] ?: arg else arg
            }
            if (raw == PresentationProcessor::class.java) {
                return when (val intentType = resolvedArgs.firstOrNull()) {
                    is Class<*> -> intentType
                    is ParameterizedType -> intentType.rawType as? Class<*>
                    else -> null
                }
            }
            for (i in params.indices) {
                if (i < resolvedArgs.size) {
                    typeArgs[params[i]] = resolvedArgs[i]
                }
            }
            current = raw
        } else {
            current = current.superclass
        }
    }
    return null
}
