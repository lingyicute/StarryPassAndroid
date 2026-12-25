/*
 * StarryPass Android — Sensitive Clipboard Manager with Scheduled Auto-Wipe
 * Copyright (C) 2024-2026 lingyicute
 * Licensed under GNU AGPL-3.0-or-later.
 */
package io.github.lingyicute.starrypass.security

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.os.SystemClock
import io.github.lingyicute.starrypass.crypto.Spv2Primitives
import io.github.lingyicute.starrypass.crypto.Spv2Spec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class SecureClipboardManager(context: Context) {

    private val clipboard = context.applicationContext
        .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var clearJob: Job? = null
    private var lastCopiedSha256: ByteArray? = null

    // Copies this manager makes are expected to echo through the listener once each.
    private var ownChangesPending = 0

    // Tracks whether an external change cleared the clip while unreadable in the foreground.
    // On Android 10+, background apps cannot read or observe clipboard changes, so scheduled
    // expiration prioritizes security by clearing unconditionally when backgrounded.
    private var replacedByOther = false

    // Declared before the listener is registered in init: properties initialise in source order.
    private val _remainingSeconds = MutableStateFlow(0)
    val remainingSeconds: StateFlow<Int> = _remainingSeconds.asStateFlow()

    private val clipChangedListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (ownChangesPending > 0) {
            ownChangesPending--
        } else {
            val expectedHash = lastCopiedSha256 ?: return@OnPrimaryClipChangedListener
            val clip = runCatching { clipboard.primaryClip }.getOrNull()
            val text = runCatching { clip?.getItemAt(0)?.text?.toString() }.getOrNull()
            val clipReadable = clip != null
            if (ClipboardWipePolicy.isReplacedByOther(expectedHash, clipReadable, text)) {
                if (clipReadable) {
                    clearJob?.cancel()
                    clearJob = null
                    _remainingSeconds.value = 0
                    resetTrackedCopy()
                } else {
                    replacedByOther = true
                }
            }
        }
    }

    init {
        clipboard.addPrimaryClipChangedListener(clipChangedListener)
    }

    /**
     * Copies [secret] marked as sensitive (`ClipDescription.EXTRA_IS_SENSITIVE`) so Android 13+
     * hides the clipboard preview popup, and schedules automatic clearing after [autoClearSeconds].
     */
    fun copySensitivePassword(label: String, secret: String, autoClearSeconds: Int): Boolean {
        var digest: ByteArray? = null
        return try {
            // Hash before touching the clipboard: if hashing fails, the previous clip and
            // its auto-clear timer must stay intact instead of stranding the new secret.
            val secretBytes = secret.toByteArray(Charsets.UTF_8)
            try {
                digest = Spv2Primitives.sha256(secretBytes)
            } finally {
                Spv2Spec.zeroize(secretBytes)
            }
            val clip = ClipData.newPlainText(label, secret)
            val extras = PersistableBundle().apply {
                val key = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ClipDescription.EXTRA_IS_SENSITIVE
                } else {
                    "android.content.extra.IS_SENSITIVE"
                }
                putBoolean(key, true)
            }
            clip.description.extras = extras
            ownChangesPending++
            try {
                clipboard.setPrimaryClip(clip)
            } catch (t: Throwable) {
                ownChangesPending--
                throw t
            }
            replacedByOther = false

            Spv2Spec.zeroize(lastCopiedSha256)
            lastCopiedSha256 = digest
            digest = null

            scheduleAutoClear(autoClearSeconds)
            true
        } catch (_: Throwable) {
            Spv2Spec.zeroize(digest)
            false
        }
    }

    fun clearClipboardNow() {
        clearJob?.cancel()
        clearJob = null
        _remainingSeconds.value = 0
        // Same rule as the timer: do not destroy something the user copied after the password.
        // Without a recorded copy there is nothing of ours to remove.
        val expectedHash = lastCopiedSha256
        if (expectedHash != null && shouldWipeNow(expectedHash)) {
            wipeSystemClipboard()
        }
        resetTrackedCopy()
    }

    fun onAutoClearTimeoutChanged(seconds: Int) {
        if (seconds <= 0) {
            clearJob?.cancel()
            clearJob = null
            _remainingSeconds.value = 0
            return
        }
        val expectedHash = lastCopiedSha256 ?: return
        if (!shouldWipeNow(expectedHash)) {
            clearJob?.cancel()
            clearJob = null
            _remainingSeconds.value = 0
            resetTrackedCopy()
            return
        }
        if (clearJob?.isActive == true) {
            if (_remainingSeconds.value > seconds) {
                scheduleAutoClear(seconds)
            }
        } else {
            scheduleAutoClear(seconds)
        }
    }

    private fun scheduleAutoClear(seconds: Int) {
        clearJob?.cancel()
        clearJob = null
        if (seconds <= 0) {
            _remainingSeconds.value = 0
            return
        }
        // The countdown lives in this process: if the system reclaims the process while the app is
        // in the background, the clipboard is not cleared.
        clearJob = scope.launch {
            // Count against a deadline on a clock that keeps running in deep sleep. A plain
            // one-second tick loop pauses while the device sleeps and would clear late.
            val deadline = SystemClock.elapsedRealtime() + seconds * 1_000L
            _remainingSeconds.value = seconds
            while (true) {
                val leftMs = deadline - SystemClock.elapsedRealtime()
                if (leftMs <= 0L) break
                // Wake on the next whole-second boundary of the remaining time.
                delay((leftMs - 1L) % 1_000L + 1L)
                val nowLeftMs = deadline - SystemClock.elapsedRealtime()
                _remainingSeconds.value = ((nowLeftMs + 999L) / 1_000L).toInt().coerceIn(0, seconds)
            }
            _remainingSeconds.value = 0
            // Clear unless the user is known to have replaced the clip with something else
            val expectedHash = lastCopiedSha256
            if (expectedHash != null && shouldWipeNow(expectedHash)) {
                wipeSystemClipboard()
            }
            resetTrackedCopy()
        }
    }

    private fun resetTrackedCopy() {
        Spv2Spec.zeroize(lastCopiedSha256)
        lastCopiedSha256 = null
        replacedByOther = false
    }

    private fun shouldWipeNow(expectedSha256: ByteArray): Boolean {
        // Android 10+ returns null to an app that is not focused, so null cannot prove
        // that the clipboard no longer holds our password.
        val clip = runCatching { clipboard.primaryClip }.getOrNull()
        val text = runCatching { clip?.getItemAt(0)?.text?.toString() }.getOrNull()
        return ClipboardWipePolicy.shouldWipe(expectedSha256, clip != null, text, replacedByOther)
    }

    // Not counted in ownChangesPending: a background wipe gets no callback on Android 10+,
    // and a stale count would hide the next external change. A foreground echo arrives after
    // resetTrackedCopy() and is ignored.
    private fun wipeSystemClipboard() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                clipboard.clearPrimaryClip()
            } else {
                clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            }
        } catch (_: Throwable) {
            // Nothing more can be done if the system refuses the write.
        }
    }
}

internal object ClipboardWipePolicy {
    /**
     * [clipReadable] is false when the clipboard is empty or hidden from this app;
     * [currentText] is the text of a readable clip, or null for non-text content.
     * [replacedByOther] is true when a change not made by us was observed since the copy.
     */
    fun shouldWipe(
        expectedSha256: ByteArray,
        clipReadable: Boolean,
        currentText: String?,
        replacedByOther: Boolean = false
    ): Boolean {
        if (!clipReadable) return !replacedByOther
        if (currentText == null) return false
        val bytes = currentText.toByteArray(Charsets.UTF_8)
        val currentHash = Spv2Primitives.sha256(bytes)
        Spv2Spec.zeroize(bytes)
        val matches = Spv2Primitives.constantTimeEquals(currentHash, expectedSha256)
        Spv2Spec.zeroize(currentHash)
        return matches
    }

    /**
     * Determines whether an unawaited primary-clip change callback means the password was
     * replaced. When the clip is still readable and matches [expectedSha256] (e.g. Android
     * TextClassifier updating clip metadata after copy), it has not been replaced.
     */
    fun isReplacedByOther(
        expectedSha256: ByteArray,
        clipReadable: Boolean,
        currentText: String?
    ): Boolean {
        if (!clipReadable) return true
        return !shouldWipe(expectedSha256, clipReadable = true, currentText = currentText)
    }
}
