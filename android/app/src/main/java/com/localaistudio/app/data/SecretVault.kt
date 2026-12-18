package com.localaistudio.app.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Names of the secrets the app keeps. */
object SecretKeys {
    const val HUGGING_FACE = "huggingface_token"
    const val HAYULA = "hayula_token"
    const val PROVIDER_BEARER = "provider_bearer_token"
}

/** Encrypts and decrypts small secret values. */
interface SecretCipher {
    fun encrypt(plain: ByteArray): ByteArray
    fun decrypt(blob: ByteArray): ByteArray
}

/**
 * AES-256-GCM with a non-exportable key held in the Android Keystore.
 * Output layout: 12-byte IV followed by ciphertext + tag.
 */
class AndroidKeystoreCipher(private val alias: String = "local_ai_studio_secrets") : SecretCipher {
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    override fun encrypt(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        return c.iv + c.doFinal(plain)
    }

    override fun decrypt(blob: ByteArray): ByteArray {
        require(blob.size > 12) { "ciphertext too short" }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 0, 12))
        return c.doFinal(blob, 12, blob.size - 12)
    }
}

/**
 * Small encrypted key/value store. Each value is encrypted on its own and stored as
 * base64 in a JSON file in app-private storage; plaintext never touches disk.
 * A value that can't be decrypted (e.g. the Keystore key was wiped) reads as empty.
 */
class SecretVault(private val file: File, private val cipher: SecretCipher) {
    private val json = Json { ignoreUnknownKeys = true }

    @Synchronized
    fun get(key: String): String {
        val encoded = readAll()[key] ?: return ""
        return runCatching {
            String(cipher.decrypt(Base64.getDecoder().decode(encoded)), Charsets.UTF_8)
        }.getOrDefault("")
    }

    /** Stores [value]; a blank value removes the entry. */
    @Synchronized
    fun put(key: String, value: String) {
        val all = readAll().toMutableMap()
        val clean = value.trim()
        if (clean.isEmpty()) {
            if (all.remove(key) == null) return
        } else {
            all[key] = Base64.getEncoder().encodeToString(cipher.encrypt(clean.toByteArray(Charsets.UTF_8)))
        }
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(json.encodeToString(VaultFile.serializer(), VaultFile(all)))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    private fun readAll(): Map<String, String> =
        if (!file.exists()) emptyMap()
        else runCatching { json.decodeFromString(VaultFile.serializer(), file.readText()).values }.getOrDefault(emptyMap())

    @Serializable
    private data class VaultFile(val values: Map<String, String> = emptyMap())
}

/**
 * Non-secret agent connection settings, remembered between launches. The Hayula default
 * is a LAN placeholder because the dashboard runs on a computer, not on the phone.
 */
@Serializable
data class AgentSettings(
    val utaDaemonUrl: String = "http://127.0.0.1:8765",
    val hayulaUrl: String = "http://192.168.1.10:5050",
    val providerPort: Int = 8080,
    val providerAllowLan: Boolean = false,
)
