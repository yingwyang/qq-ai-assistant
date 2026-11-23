package com.qqai.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OneBotSignatureTest {

    private static final String SECRET = "rXgymtkWz6LjRF4MDR8QJqHcpGrmAALH";
    private static final String BODY = "{\"post_type\":\"message\",\"message_id\":13}";

    @Test
    void signAndVerifyRoundTrip() {
        String sig = OneBotSignature.sign(SECRET, BODY);
        assertTrue(sig.startsWith("sha1="));
        assertTrue(OneBotSignature.verify(SECRET, BODY, sig));
        // 不带前缀也接受
        assertTrue(OneBotSignature.verify(SECRET, BODY, sig.substring(5)));
    }

    @Test
    void tamperedBodyFails() {
        String sig = OneBotSignature.sign(SECRET, BODY);
        assertFalse(OneBotSignature.verify(SECRET, BODY + " ", sig));
    }

    @Test
    void wrongSecretFails() {
        String sig = OneBotSignature.sign("another-secret", BODY);
        assertFalse(OneBotSignature.verify(SECRET, BODY, sig));
    }

    @Test
    void missingInputsFailClosed() {
        assertFalse(OneBotSignature.verify("", BODY, "sha1=abc"));
        assertFalse(OneBotSignature.verify(SECRET, BODY, null));
    }
}
