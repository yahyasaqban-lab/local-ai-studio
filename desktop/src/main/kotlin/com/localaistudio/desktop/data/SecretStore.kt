package com.localaistudio.desktop.data

import com.github.javakeyring.Keyring
import com.github.javakeyring.PasswordAccessException
import kotlinx.serialization.Serializable

/** Names of the secrets the app keeps. */
object SecretKeys {
    const val HUGGING_FACE = "huggingface_token"
    const val HAYULA = "hayula_token"
    const val PROVIDER_BEARER = "provider_bearer_token"
}

/** Stores small secret values outside the app's plain files. */
interface SecretStore {
    /** True when values survive a restart (an OS keyring is available). */
    val isPersistent: Boolean
    fun get(key: String): String
    /** Stores [value]; a blank value removes the entry. */
    fun put(key: String, value: String)
}

/**
 * OS credential store: macOS Keychain, Windows Credential Manager, or the Linux
 * Secret Service (GNOME Keyring / KWallet), via java-keyring.
 */
class KeyringSecretStore private constructor(private val keyring: Keyring) : SecretStore {
    override val isPersistent = true

    override fun get(key: String): String = synchronized(this) {
        try {
            keyring.getPassword(SERVICE, key).orEmpty()
        } catch (_: PasswordAccessException) {
            ""
        }
    }

    override fun put(key: String, value: String): Unit = synchronized(this) {
        val clean = value.trim()
        if (clean.isEmpty()) {
            try { keyring.deletePassword(SERVICE, key) } catch (_: PasswordAccessException) { }
        } else {
            keyring.setPassword(SERVICE, key, clean)
        }
    }

    companion object {
        const val SERVICE = "Local AI Studio"

        /** Returns null when no keyring backend works on this machine. */
        fun createOrNull(): KeyringSecretStore? = runCatching {
            val kr = Keyring.create()
            // Exercise the backend once so a broken Secret Service fails here, not later.
            try { kr.getPassword(SERVICE, "__probe__") } catch (_: PasswordAccessException) { }
            KeyringSecretStore(kr)
        }.getOrNull()
    }
}

/** Fallback when no keyring exists: secrets last for this session only, never written to disk. */
class InMemorySecretStore : SecretStore {
    private val values = java.util.concurrent.ConcurrentHashMap<String, String>()
    override val isPersistent = false
    override fun get(key: String): String = values[key].orEmpty()
    override fun put(key: String, value: String) {
        val clean = value.trim()
        if (clean.isEmpty()) values.remove(key) else values[key] = clean
    }
}

/** Non-secret agent connection settings, remembered between launches. */
@Serializable
data class AgentSettings(
    val utaDaemonUrl: String = "http://127.0.0.1:8765",
    val hayulaUrl: String = "http://127.0.0.1:5050",
    val providerPort: Int = 8080,
    val providerAllowLan: Boolean = false,
)
