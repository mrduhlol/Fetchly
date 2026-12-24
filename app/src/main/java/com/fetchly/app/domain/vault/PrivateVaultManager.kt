package com.fetchly.app.domain.vault

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.File
import java.security.MessageDigest

private val Context.vaultData by preferencesDataStore(name = "fetchly_private_vault")

/** Lock state of the Private Vault. */
data class VaultLockState(
    val isLocked: Boolean = true,
    val hasPinConfigured: Boolean = false,
    val biometricEnabled: Boolean = false,
    val failedAttempts: Int = 0,
)

/** Persistence abstraction for vault PIN hash and biometric preference. */
interface VaultPinStorage {
    val pinHash: Flow<String?>
    val biometricEnabled: Flow<Boolean>
    suspend fun savePinHash(hash: String)
    suspend fun clearPinHash()
    suspend fun setBiometricEnabled(enabled: Boolean)
}

/** DataStore-backed vault credential store for production Android use. */
class DataStoreVaultPinStorage(context: Context) : VaultPinStorage {
    private val appContext = context.applicationContext

    override val pinHash: Flow<String?> = appContext.vaultData.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[KEY_PIN_HASH] }

    override val biometricEnabled: Flow<Boolean> = appContext.vaultData.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[KEY_BIOMETRIC_ENABLED] ?: false }

    override suspend fun savePinHash(hash: String) {
        appContext.vaultData.edit { prefs -> prefs[KEY_PIN_HASH] = hash }
    }

    override suspend fun clearPinHash() {
        appContext.vaultData.edit { prefs -> prefs.remove(KEY_PIN_HASH) }
    }

    override suspend fun setBiometricEnabled(enabled: Boolean) {
        appContext.vaultData.edit { prefs -> prefs[KEY_BIOMETRIC_ENABLED] = enabled }
    }

    private companion object {
        val KEY_PIN_HASH = stringPreferencesKey("vault_pin_hash")
        val KEY_BIOMETRIC_ENABLED = booleanPreferencesKey("vault_biometric_enabled")
    }
}

/** In-memory vault credential store for unit tests and Compose previews. */
class InMemoryVaultPinStorage(
    initialHash: String? = null,
    initialBiometric: Boolean = false,
) : VaultPinStorage {
    private val _pinHash = MutableStateFlow(initialHash)
    private val _biometricEnabled = MutableStateFlow(initialBiometric)

    override val pinHash: Flow<String?> = _pinHash.asStateFlow()
    override val biometricEnabled: Flow<Boolean> = _biometricEnabled.asStateFlow()

    override suspend fun savePinHash(hash: String) {
        _pinHash.value = hash
    }

    override suspend fun clearPinHash() {
        _pinHash.value = null
    }

    override suspend fun setBiometricEnabled(enabled: Boolean) {
        _biometricEnabled.value = enabled
    }
}

/**
 * Manages the Private Vault directory (with `.nomedia` hiding from system galleries),
 * safe vault file path resolution, and PIN/biometric lock state.
 */
class PrivateVaultManager(
    val vaultDir: File,
    private val storage: VaultPinStorage,
) {
    private val _lockState = MutableStateFlow(VaultLockState())
    val lockState: StateFlow<VaultLockState> = _lockState.asStateFlow()

    /** Ensures the vault directory and its `.nomedia` sentinel file exist. */
    fun ensureNoMedia(): File {
        if (!vaultDir.exists()) {
            vaultDir.mkdirs()
        }
        val noMedia = File(vaultDir, NO_MEDIA_FILENAME)
        if (!noMedia.exists()) {
            noMedia.createNewFile()
        }
        return noMedia
    }

    /** Returns true if the vault directory contains a `.nomedia` sentinel file. */
    fun hasNoMedia(): Boolean = File(vaultDir, NO_MEDIA_FILENAME).exists()

    /**
     * Resolves a safe file path inside [vaultDir], stripping any directory traversal
     * segments so files can never escape the vault.
     */
    fun resolveVaultFile(fileName: String): File {
        ensureNoMedia()
        val sanitized = File(fileName).name.ifBlank { "vault_item" }
        return File(vaultDir, sanitized)
    }

    /** Lists all media files stored in the vault, excluding `.nomedia`. */
    fun listVaultFiles(): List<File> {
        if (!vaultDir.exists()) return emptyList()
        return vaultDir.listFiles()
            ?.filter { it.isFile && it.name != NO_MEDIA_FILENAME }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
    }

    /** Synchronizes in-memory lock state with persisted PIN & biometric settings. */
    suspend fun refreshState() {
        val hasPin = !storage.pinHash.first().isNullOrBlank()
        val biometric = storage.biometricEnabled.first()
        _lockState.value = _lockState.value.copy(
            hasPinConfigured = hasPin,
            biometricEnabled = biometric,
            isLocked = if (hasPin || biometric) _lockState.value.isLocked else false,
        )
    }

    /** Sets a new numeric PIN (4 to 8 digits), hashes it, and keeps the vault unlocked. */
    suspend fun setPin(pin: String): Boolean {
        if (pin.length !in MIN_PIN_LENGTH..MAX_PIN_LENGTH || !pin.all { it.isDigit() }) {
            return false
        }
        storage.savePinHash(hashPin(pin))
        _lockState.value = _lockState.value.copy(
            hasPinConfigured = true,
            isLocked = false,
            failedAttempts = 0,
        )
        return true
    }

    /** Removes the configured PIN and unlocks the vault if biometric is also disabled. */
    suspend fun clearPin() {
        storage.clearPinHash()
        val biometric = storage.biometricEnabled.first()
        _lockState.value = _lockState.value.copy(
            hasPinConfigured = false,
            isLocked = if (biometric) _lockState.value.isLocked else false,
            failedAttempts = 0,
        )
    }

    /** Enables or disables biometric unlock. */
    suspend fun setBiometricEnabled(enabled: Boolean) {
        storage.setBiometricEnabled(enabled)
        _lockState.value = _lockState.value.copy(biometricEnabled = enabled)
    }

    /** Attempts to unlock the vault with the provided PIN. */
    suspend fun unlockWithPin(pin: String): Boolean {
        val storedHash = storage.pinHash.first() ?: return false
        val matches = storedHash == hashPin(pin)
        if (matches) {
            _lockState.value = _lockState.value.copy(
                isLocked = false,
                failedAttempts = 0,
            )
        } else {
            _lockState.value = _lockState.value.copy(
                failedAttempts = _lockState.value.failedAttempts + 1,
            )
        }
        return matches
    }

    /** Unlocks the vault after a successful system BiometricPrompt authentication. */
    fun unlockWithBiometric() {
        _lockState.value = _lockState.value.copy(
            isLocked = false,
            failedAttempts = 0,
        )
    }

    /** Immediately locks the vault. */
    fun lock() {
        _lockState.value = _lockState.value.copy(isLocked = true)
    }

    companion object {
        const val NO_MEDIA_FILENAME = ".nomedia"
        const val DEFAULT_VAULT_DIR_NAME = ".fetchly_vault"
        const val MIN_PIN_LENGTH = 4
        const val MAX_PIN_LENGTH = 8
        private const val PIN_SALT = "fetchly.vault.v2.5"

        fun defaultVaultDir(context: Context): File =
            File(context.applicationContext.filesDir, DEFAULT_VAULT_DIR_NAME)

        internal fun hashPin(pin: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val bytes = digest.digest("$PIN_SALT:$pin".toByteArray(Charsets.UTF_8))
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}
