package com.localaistudio.desktop

import com.localaistudio.desktop.data.InMemorySecretStore
import com.localaistudio.desktop.data.KeyringSecretStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Test

class SecretStoreTests {
    @Test
    fun inMemoryStoreTrimsAndRemovesBlank() {
        val store = InMemorySecretStore()
        assertFalse(store.isPersistent)
        store.put("k", "  value  ")
        assertEquals("value", store.get("k"))
        store.put("k", " ")
        assertEquals("", store.get("k"))
    }

    /** Touches the real OS keyring, so it only runs with KEYRING_IT=1. */
    @Test
    fun keyringRoundTrip() {
        assumeTrue(System.getenv("KEYRING_IT") == "1")
        val store = KeyringSecretStore.createOrNull()
        assumeTrue("no keyring backend", store != null)
        val key = "__local_ai_studio_test__"
        try {
            store!!.put(key, "tok-مرحبا-123")
            assertEquals("tok-مرحبا-123", store.get(key))
        } finally {
            store!!.put(key, "")
        }
        assertEquals("", store.get(key))
    }
}
