package com.smarttravel.common.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Base64;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JwtTokenProviderTest {

    private JwtTokenProvider jwtTokenProvider;

    private static final String TEST_SECRET = Base64.getEncoder().encodeToString("A".repeat(64).getBytes(StandardCharsets.UTF_8));
    private static final long TEST_EXPIRATION = 3600000; // 1 hour

    @BeforeEach
    void setUp() {
        jwtTokenProvider = new JwtTokenProvider();
        ReflectionTestUtils.setField(jwtTokenProvider, "jwtSecret", TEST_SECRET);
        ReflectionTestUtils.setField(jwtTokenProvider, "jwtExpirationMs", TEST_EXPIRATION);
    }

    @Test
    @DisplayName("Missing JWT secret must fail startup validation")
    void testMissingSecretFailsValidation() {
        JwtTokenProvider provider = new JwtTokenProvider();
        ReflectionTestUtils.setField(provider, "jwtSecret", "");
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, provider::validateSecret);
    }

    @Test
    @DisplayName("JWT secret shorter than 512 bits must fail validation")
    void testShortSecretFailsValidation() {
        JwtTokenProvider provider = new JwtTokenProvider();
        ReflectionTestUtils.setField(provider, "jwtSecret",
                Base64.getEncoder().encodeToString("too-short".getBytes(StandardCharsets.UTF_8)));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, provider::validateSecret);
    }

    @Test
    @DisplayName("Malformed Base64 JWT secret must fail validation")
    void testMalformedSecretFailsValidation() {
        JwtTokenProvider provider = new JwtTokenProvider();
        ReflectionTestUtils.setField(provider, "jwtSecret", "not-valid-base64!");
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, provider::validateSecret);
    }

    @Test
    @DisplayName("Generate and validate valid JWT token with claims")
    void testGenerateAndValidateToken() {
        String userId = "user_123456";
        String email = "traveler@smarttravel.com";
        List<String> roles = List.of("ROLE_USER");

        String token = jwtTokenProvider.generateTokenFromUserIdAndEmail(userId, email, roles);

        assertNotNull(token);
        assertTrue(jwtTokenProvider.validateToken(token));
        assertEquals(userId, jwtTokenProvider.getUserIdFromToken(token));
        assertEquals(email, jwtTokenProvider.getEmailFromToken(token));
        assertEquals(TEST_EXPIRATION, jwtTokenProvider.getJwtExpirationMs());
    }

    @Test
    @DisplayName("Expired JWT token should fail validation")
    void testExpiredToken() {
        JwtTokenProvider expiredProvider = new JwtTokenProvider();
        ReflectionTestUtils.setField(expiredProvider, "jwtSecret", TEST_SECRET);
        ReflectionTestUtils.setField(expiredProvider, "jwtExpirationMs", -1000L); // Expired 1 second ago

        String expiredToken = expiredProvider.generateTokenFromUserIdAndEmail(
                "user_expired", "expired@smarttravel.com", List.of("ROLE_USER")
        );

        assertFalse(expiredProvider.validateToken(expiredToken));
    }

    @Test
    @DisplayName("Invalid or tampered token should fail validation")
    void testInvalidToken() {
        String invalidToken = "eyJhbGciOiJIUzUxMiJ9.tamperedPayload.invalidSignature";
        assertFalse(jwtTokenProvider.validateToken(invalidToken));
    }

    @Test
    @DisplayName("Empty or null token should fail validation")
    void testEmptyToken() {
        assertFalse(jwtTokenProvider.validateToken(""));
        assertFalse(jwtTokenProvider.validateToken(null));
    }

    @Test
    @DisplayName("Refresh tokens are distinct from access tokens and preserve rememberMe flag")
    void testRefreshTokenDistinctFromAccessToken() {
        String accessToken = jwtTokenProvider.generateTokenFromUserIdAndEmail(
                "user_1", "user@smarttravel.com", List.of("ROLE_USER"), false);
        String refreshToken = jwtTokenProvider.generateRefreshToken(
                "user_1", "user@smarttravel.com", List.of("ROLE_USER"), true);

        assertTrue(jwtTokenProvider.validateToken(accessToken));
        assertTrue(jwtTokenProvider.isAccessToken(accessToken));
        assertTrue(jwtTokenProvider.validateToken(refreshToken));
        assertTrue(jwtTokenProvider.isRefreshToken(refreshToken));
        assertTrue(jwtTokenProvider.isRememberMeToken(refreshToken));
        assertFalse(jwtTokenProvider.isAccessToken(refreshToken));
        assertFalse(jwtTokenProvider.isRefreshToken(accessToken));
        assertEquals("user_1", jwtTokenProvider.getUserIdFromToken(refreshToken));
    }
}
