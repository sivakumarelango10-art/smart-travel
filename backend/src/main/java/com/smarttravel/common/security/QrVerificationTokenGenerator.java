package com.smarttravel.common.security;

import java.security.SecureRandom;
import java.util.Base64;

/** Generates non-PII, high-entropy tokens for publicly verifiable booking documents. */
public final class QrVerificationTokenGenerator {
    private static final SecureRandom RANDOM = new SecureRandom();
    private QrVerificationTokenGenerator() {}
    public static String generate() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
