package com.qqai.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SecretCipherTest {

    private final SecretCipher cipher = new SecretCipher("unit-test-key-32-bytes-long-000", "");

    @Test
    void encryptDecryptRoundTrip() {
        String plain = "app-secret-1234567890";
        String encrypted = cipher.encrypt(plain);
        assertNotEquals(plain, encrypted);
        assertTrue(cipher.isEncrypted(encrypted));
        assertEquals(plain, cipher.decrypt(encrypted));
    }

    @Test
    void legacyPlaintextPassesThrough() {
        assertEquals("plain-old-secret", cipher.decrypt("plain-old-secret"));
        assertFalse(cipher.isEncrypted("plain-old-secret"));
    }

    @Test
    void encryptIsIdempotent() {
        String once = cipher.encrypt("secret-value-1234");
        assertEquals(once, cipher.encrypt(once));
    }

    @Test
    void tamperedCiphertextReturnsEmptyInsteadOfThrowing() {
        String encrypted = cipher.encrypt("secret-value-1234");
        String tampered = encrypted.substring(0, encrypted.length() - 4) + "AAAA";
        assertEquals("", cipher.decrypt(tampered));
    }

    @Test
    void blankValuesStayBlank() {
        assertNull(cipher.encrypt(null));
        assertEquals("", cipher.encrypt(""));
        assertNull(cipher.decrypt(null));
    }
}
