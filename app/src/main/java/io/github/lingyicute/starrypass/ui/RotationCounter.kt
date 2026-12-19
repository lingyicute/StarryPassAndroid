package io.github.lingyicute.starrypass.ui

import io.github.lingyicute.starrypass.crypto.Spv2Spec

// Never turn a pasted value into a different rotation by dropping characters.
internal fun parseRotationCounter(text: String): Int? {
    if (!text.all { it.isDigit() }) return null
    return text.toIntOrNull()?.takeIf { it in Spv2Spec.MIN_COUNTER..Spv2Spec.MAX_COUNTER }
}
