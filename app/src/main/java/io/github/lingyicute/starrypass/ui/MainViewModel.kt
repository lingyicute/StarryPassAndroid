/*
 * StarryPass Android — Main Reactive ViewModel
 * Copyright (C) 2024-2026 lingyicute
 * Licensed under GNU AGPL-3.0-or-later.
 */
package io.github.lingyicute.starrypass.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.lingyicute.starrypass.StarryPassApp
import io.github.lingyicute.starrypass.crypto.Spv2ErrorCode
import io.github.lingyicute.starrypass.crypto.Spv2Mode
import io.github.lingyicute.starrypass.crypto.Spv2Spec
import io.github.lingyicute.starrypass.crypto.Spv2Tier
import io.github.lingyicute.starrypass.crypto.StrengthEstimate
import io.github.lingyicute.starrypass.crypto.StrengthReason
import io.github.lingyicute.starrypass.data.AppSettings
import io.github.lingyicute.starrypass.data.PresetRotationResult
import io.github.lingyicute.starrypass.data.SitePreset
import io.github.lingyicute.starrypass.data.ThemePreference
import io.github.lingyicute.starrypass.security.BiometricHardwareStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

data class GeneratorUiState(
    val master: String = "",
    val code: String = "",
    val length: Int = Spv2Spec.DEFAULT_LENGTH,
    val mode: Spv2Mode = Spv2Mode.FULL,
    val counter: Int = Spv2Spec.DEFAULT_COUNTER,
    val tier: Spv2Tier = Spv2Tier.STANDARD,
    val policyExpanded: Boolean = false,
    val derivedPassword: String? = null,
    val isDeriving: Boolean = false,
    val lastCached: Boolean = false,
    val lastElapsedMs: Long = 0L,
    val errorCode: Spv2ErrorCode? = null,
    val strength: StrengthEstimate = StrengthEstimate(0, 0, StrengthReason.EMPTY),
    val maskOutput: Boolean = false,
    val katVerified: Boolean = false
) {
    override fun toString(): String =
        "GeneratorUiState(master=<redacted>, code=$code, length=$length, mode=$mode, counter=$counter, " +
            "tier=$tier, derivedPassword=${if (derivedPassword == null) "null" else "<redacted>"}, " +
            "isDeriving=$isDeriving, errorCode=$errorCode)"
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as StarryPassApp
    private val engine = app.engine
    private val prefsRepo = app.preferencesRepository
    val biometricVault = app.biometricVault
    val clipboardManager = app.clipboardManager

    val settingsState: StateFlow<AppSettings> = prefsRepo.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = AppSettings()
    )

    val presetsState: StateFlow<List<SitePreset>> = prefsRepo.presetsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = emptyList()
    )

    val biometricEnrolledState: StateFlow<Boolean> = biometricVault.isEnrolled
    val clipboardCountdownState: StateFlow<Int> = clipboardManager.remainingSeconds

    private val _uiState = MutableStateFlow(
        GeneratorUiState(katVerified = engine.isSelfTestVerified)
    )
    val uiState: StateFlow<GeneratorUiState> = _uiState.asStateFlow()

    private val derivation = GeneratorDerivationCoordinator(
        scope = viewModelScope,
        state = _uiState,
        derive = engine::derive,
        isSelfTestVerified = { engine.isSelfTestVerified },
        currentWipeGeneration = { app.sessionWipes.generation.value }
    )

    // Capture before launching so a wipe between construction and collection is not missed.
    private var observedWipe = app.sessionWipes.generation.value

    init {
        viewModelScope.launch {
            runCatching { engine.runSelfTest() }
            _uiState.update { it.copy(katVerified = engine.isSelfTestVerified) }
        }

        viewModelScope.launch {
            app.sessionWipes.generation.collect { generation ->
                if (generation != observedWipe) {
                    observedWipe = generation
                    biometricVault.cancelPendingAuthentication()
                    derivation.cancel()
                    _uiState.update { state ->
                        state.copy(
                            master = "",
                            derivedPassword = null,
                            isDeriving = false,
                            lastCached = false,
                            lastElapsedMs = 0L,
                            errorCode = null,
                            strength = StrengthEstimate(0, 0, StrengthReason.EMPTY),
                            maskOutput = false
                        )
                    }
                }
            }
        }
    }

    fun onMasterChanged(newMaster: String) {
        derivation.updateInputs(debounceMs = 280L) { it.copy(master = newMaster) }
    }

    fun onCodeChanged(newCode: String) {
        derivation.updateInputs(debounceMs = 280L) { it.copy(code = newCode) }
    }

    fun clearCode() {
        derivation.updateInputs(debounceMs = 0L) { it.copy(code = "") }
    }

    fun resetAll() {
        observedWipe = app.sessionWipes.invalidate()
        biometricVault.cancelPendingAuthentication()
        derivation.cancel()
        _uiState.update {
            it.copy(
                master = "",
                code = "",
                derivedPassword = null,
                isDeriving = false,
                lastCached = false,
                lastElapsedMs = 0L,
                errorCode = null,
                strength = StrengthEstimate(0, 0, StrengthReason.EMPTY),
                maskOutput = false
            )
        }
        viewModelScope.launch {
            engine.wipeSession()
        }
    }

    fun setPolicyExpanded(expanded: Boolean) {
        _uiState.update { it.copy(policyExpanded = expanded) }
    }

    fun toggleMaskOutput() {
        _uiState.update { it.copy(maskOutput = !it.maskOutput) }
    }

    fun onLengthChanged(newLength: Int, immediate: Boolean = true) {
        val clamped = Spv2Spec.clampLength(newLength)
        derivation.updateInputs(debounceMs = if (immediate) 40L else 280L) { it.copy(length = clamped) }
    }

    fun onModeChanged(newMode: Spv2Mode) {
        derivation.updateInputs(debounceMs = 0L) { current ->
            if (current.mode == newMode) return@updateInputs current
            val adjustedLen = when {
                // Mirror upstream UX: selecting PIN while >8 defaults to 6-digit PIN
                newMode == Spv2Mode.PIN && current.length > 8 -> 6
                // Returning from short PIN to Full/Alnum restores sensible 16-char default
                current.mode == Spv2Mode.PIN && current.length <= 8 -> 16
                else -> current.length
            }
            current.copy(mode = newMode, length = adjustedLen)
        }
    }

    fun onCounterChanged(newCounter: Int) {
        val clamped = Spv2Spec.clampCounter(newCounter)
        derivation.updateInputs(debounceMs = 0L) { it.copy(counter = clamped) }
    }

    fun onTierChanged(newTier: Spv2Tier) {
        derivation.updateInputs(debounceMs = 60L) { it.copy(tier = newTier) }
    }

    fun applyPreset(preset: SitePreset) {
        derivation.updateInputs(debounceMs = 0L) {
            it.copy(
                code = preset.code,
                mode = preset.mode,
                length = Spv2Spec.clampLength(preset.length),
                counter = Spv2Spec.clampCounter(preset.counter),
                tier = preset.tier
            )
        }
    }

    // A failed write (e.g. disk full) must not crash the app; the stored value stays unchanged.
    private fun launchWrite(block: suspend () -> Unit) = viewModelScope.launch {
        try {
            block()
        } catch (_: IOException) {
        }
    }

    fun saveCurrentAsPreset(onSaved: () -> Unit) {
        val s = _uiState.value
        val trimmedCode = Spv2Spec.ecmaTrim(s.code)
        if (trimmedCode.isEmpty()) return
        launchWrite {
            prefsRepo.savePresetPolicy(
                SitePreset(
                    code = trimmedCode,
                    modeKey = s.mode.key,
                    length = s.length,
                    counter = s.counter,
                    tierKey = s.tier.key
                )
            )
            onSaved()
        }
    }

    fun upsertPreset(preset: SitePreset) {
        val cleanCode = Spv2Spec.ecmaTrim(preset.code)
        if (cleanCode.isEmpty()) return
        fun syncGeneratorPolicy() {
            derivation.updateInputs(debounceMs = 0L) {
                it.copy(
                    code = cleanCode,
                    mode = preset.mode,
                    length = Spv2Spec.clampLength(preset.length),
                    counter = Spv2Spec.clampCounter(preset.counter),
                    tier = preset.tier
                )
            }
        }
        val cleanId = Spv2Spec.ecmaTrim(preset.id)
        val previousCode = presetsState.value.firstOrNull { it.id == cleanId }?.code
        val activeCode = Spv2Spec.ecmaTrim(_uiState.value.code)
        val synced = activeCode == cleanCode || (previousCode != null && activeCode == previousCode)
        if (synced) {
            syncGeneratorPolicy()
        }
        launchWrite {
            if (!synced) {
                val storedCode = prefsRepo.presetsFlow.first().firstOrNull { it.id == cleanId }?.code
                if (storedCode != null && Spv2Spec.ecmaTrim(_uiState.value.code) == storedCode) {
                    syncGeneratorPolicy()
                }
            }
            prefsRepo.upsertPreset(preset)
        }
    }

    fun deletePreset(id: String) {
        launchWrite { prefsRepo.deletePreset(id) }
    }

    fun incrementPresetRotation(id: String, onResult: (PresetRotationResult) -> Unit) {
        viewModelScope.launch {
            val result = try {
                prefsRepo.incrementPresetCounter(id)
            } catch (_: IOException) {
                // A failed write must not crash the app, but the caller needs to know the
                // rotation did not happen instead of waiting for a result that never comes.
                onResult(PresetRotationResult.Failed)
                return@launch
            }
            if (result is PresetRotationResult.Updated) {
                // If this preset's code is currently active in the generator, sync its policy too!
                if (Spv2Spec.ecmaTrim(_uiState.value.code) == result.preset.code) {
                    applyPreset(result.preset)
                }
            }
            onResult(result)
        }
    }

    fun copyCurrentPassword(label: String): Boolean {
        val state = _uiState.value
        if (state.isDeriving) return false
        val pwd = state.derivedPassword ?: return false
        val clearSec = settingsState.value.clipboardAutoClearSeconds
        return clipboardManager.copySensitivePassword(label, pwd, clearSec)
    }

    fun clearClipboardNow() {
        clipboardManager.clearClipboardNow()
    }

    // Settings updates
    fun setTheme(theme: ThemePreference) {
        launchWrite { prefsRepo.setTheme(theme) }
    }

    fun cycleTheme() {
        val next = when (settingsState.value.theme) {
            ThemePreference.SYSTEM -> ThemePreference.DARK
            ThemePreference.DARK -> ThemePreference.LIGHT
            ThemePreference.LIGHT -> ThemePreference.SYSTEM
        }
        setTheme(next)
    }

    fun setDynamicColor(enabled: Boolean) {
        launchWrite { prefsRepo.setDynamicColor(enabled) }
    }

    fun setFlagSecure(enabled: Boolean) {
        launchWrite { prefsRepo.setFlagSecure(enabled) }
    }

    fun setWipeOnBackground(enabled: Boolean) {
        launchWrite { prefsRepo.setWipeOnBackground(enabled) }
    }

    fun setClipboardAutoClearSeconds(seconds: Int) {
        val coerced = seconds.coerceAtLeast(0)
        clipboardManager.onAutoClearTimeoutChanged(coerced)
        launchWrite { prefsRepo.setClipboardAutoClearSeconds(coerced) }
    }

    fun setColorizePassword(enabled: Boolean) {
        launchWrite { prefsRepo.setColorizePassword(enabled) }
    }

    fun queryBiometricHardware(): BiometricHardwareStatus = biometricVault.queryHardwareStatus()

}
