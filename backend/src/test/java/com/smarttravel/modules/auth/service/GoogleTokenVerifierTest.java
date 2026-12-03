package com.smarttravel.modules.auth.service;

import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier;
import com.google.api.client.json.webtoken.JsonWebSignature;
import com.smarttravel.common.exception.UnauthorizedException;
import com.smarttravel.modules.auth.dto.GoogleTokenPayload;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Base64;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GoogleTokenVerifierTest {

    private static final String TEST_CLIENT_ID = "test-google-client-id.apps.googleusercontent.com";

    @Mock
    private GoogleIdTokenVerifier mockIdTokenVerifier;

    private GoogleTokenVerifierImpl verifier;

    @BeforeEach
    void setUp() {
        verifier = new GoogleTokenVerifierImpl(TEST_CLIENT_ID, mockIdTokenVerifier);
    }

    private GoogleIdToken buildGoogleIdToken(String issuer, String audience, String subject, String email,
                                             Boolean emailVerified, Long expSeconds, Long iatSeconds,
                                             String name, String givenName, String familyName, String picture) {
        JsonWebSignature.Header header = new JsonWebSignature.Header();
        header.setAlgorithm("RS256");
        GoogleIdToken.Payload payload = new GoogleIdToken.Payload();
        payload.setIssuer(issuer);
        payload.setAudience(Collections.singletonList(audience));
        payload.setSubject(subject);
        payload.setEmail(email);
        payload.setEmailVerified(emailVerified);
        payload.setExpirationTimeSeconds(expSeconds);
        payload.setIssuedAtTimeSeconds(iatSeconds);
        payload.set("name", name);
        payload.set("given_name", givenName);
        payload.set("family_name", familyName);
        payload.set("picture", picture);
        return new GoogleIdToken(header, payload, new byte[]{1, 2, 3}, new byte[]{4, 5, 6});
    }

    @Test
    @DisplayName("1. Valid cryptographically verified Google ID token passes verification")
    void testValidGoogleCredential() throws Exception {
        long now = Instant.now().getEpochSecond();
        GoogleIdToken idToken = buildGoogleIdToken(
                "https://accounts.google.com",
                TEST_CLIENT_ID,
                "109876543210987654321",
                "traveler.google@gmail.com",
                true,
                now + 3600,
                now,
                "Rahul Google",
                "Rahul",
                "Google",
                "https://lh3.googleusercontent.com/a/photo.jpg"
        );
        when(mockIdTokenVerifier.verify("valid.google.idtoken")).thenReturn(idToken);

        GoogleTokenPayload payload = verifier.verify("valid.google.idtoken");

        assertNotNull(payload);
        assertEquals("109876543210987654321", payload.subject());
        assertEquals("traveler.google@gmail.com", payload.email());
        assertTrue(payload.emailVerified());
        assertEquals("Rahul Google", payload.name());
        assertEquals("Rahul", payload.firstName());
        assertEquals("Google", payload.lastName());
        assertEquals("https://lh3.googleusercontent.com/a/photo.jpg", payload.pictureUrl());
    }

    @Test
    @DisplayName("2. Missing / null / blank credential throws UnauthorizedException")
    void testMissingCredential() {
        assertThrows(UnauthorizedException.class, () -> verifier.verify(null));
        assertThrows(UnauthorizedException.class, () -> verifier.verify("   "));
    }

    @Test
    @DisplayName("3. Unsigned or forged JWT rejected when GoogleIdTokenVerifier returns null (no unverified fallback)")
    void testForgedUnsignedJwtRejected() throws Exception {
        String header = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"alg\":\"RS256\"}".getBytes(StandardCharsets.UTF_8));
        String body = Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("{\"iss\":\"https://accounts.google.com\",\"sub\":\"123\",\"email\":\"admin@smarttravel.com\",\"email_verified\":true,\"aud\":\"" + TEST_CLIENT_ID + "\",\"exp\":" + (Instant.now().getEpochSecond() + 3600) + "}")
                        .getBytes(StandardCharsets.UTF_8)
        );
        String forgedToken = header + "." + body + ".ZmFrZS1zaWduYXR1cmU";

        when(mockIdTokenVerifier.verify(forgedToken)).thenReturn(null);

        assertThrows(UnauthorizedException.class, () -> verifier.verify(forgedToken));
    }

    @Test
    @DisplayName("4. Unverified Google email throws UnauthorizedException")
    void testUnverifiedEmailRejected() throws Exception {
        long now = Instant.now().getEpochSecond();
        GoogleIdToken idToken = buildGoogleIdToken(
                "https://accounts.google.com",
                TEST_CLIENT_ID,
                "10987654321",
                "unverified@gmail.com",
                false,
                now + 3600,
                now,
                "Unverified User",
                null,
                null,
                null
        );
        when(mockIdTokenVerifier.verify("unverified-token")).thenReturn(idToken);

        UnauthorizedException ex = assertThrows(UnauthorizedException.class, () -> verifier.verify("unverified-token"));
        assertTrue(ex.getMessage().contains("not verified"));
    }

    @Test
    @DisplayName("5. Wrong audience throws UnauthorizedException")
    void testWrongAudience() throws Exception {
        long now = Instant.now().getEpochSecond();
        GoogleIdToken idToken = buildGoogleIdToken(
                "https://accounts.google.com",
                "malicious-app-client-id.apps.googleusercontent.com",
                "10987654321",
                "wrongaud@gmail.com",
                true,
                now + 3600,
                now,
                "Wrong Aud",
                null,
                null,
                null
        );
        when(mockIdTokenVerifier.verify("wrong-aud-token")).thenReturn(idToken);

        UnauthorizedException ex = assertThrows(UnauthorizedException.class, () -> verifier.verify("wrong-aud-token"));
        assertTrue(ex.getMessage().contains("audience mismatch"));
    }

    @Test
    @DisplayName("6. Wrong issuer throws UnauthorizedException")
    void testWrongIssuer() throws Exception {
        long now = Instant.now().getEpochSecond();
        GoogleIdToken idToken = buildGoogleIdToken(
                "https://evil-identity-provider.com",
                TEST_CLIENT_ID,
                "10987654321",
                "imposter@gmail.com",
                true,
                now + 3600,
                now,
                "Imposter",
                null,
                null,
                null
        );
        when(mockIdTokenVerifier.verify("wrong-iss-token")).thenReturn(idToken);

        UnauthorizedException ex = assertThrows(UnauthorizedException.class, () -> verifier.verify("wrong-iss-token"));
        assertTrue(ex.getMessage().contains("issuer"));
    }

    @Test
    @DisplayName("7. Expired token throws UnauthorizedException")
    void testExpiredToken() throws Exception {
        long now = Instant.now().getEpochSecond();
        GoogleIdToken idToken = buildGoogleIdToken(
                "https://accounts.google.com",
                TEST_CLIENT_ID,
                "10987654321",
                "expired@gmail.com",
                true,
                now - 3600,
                now - 7200,
                "Expired User",
                null,
                null,
                null
        );
        when(mockIdTokenVerifier.verify("expired-token")).thenReturn(idToken);

        UnauthorizedException ex = assertThrows(UnauthorizedException.class, () -> verifier.verify("expired-token"));
        assertTrue(ex.getMessage().contains("expired"));
    }

    @Test
    @DisplayName("8. Future issued-at time throws UnauthorizedException")
    void testFutureIatRejected() throws Exception {
        long now = Instant.now().getEpochSecond();
        GoogleIdToken idToken = buildGoogleIdToken(
                "https://accounts.google.com",
                TEST_CLIENT_ID,
                "10987654321",
                "future@gmail.com",
                true,
                now + 7200,
                now + 3600,
                "Future User",
                null,
                null,
                null
        );
        when(mockIdTokenVerifier.verify("future-iat-token")).thenReturn(idToken);

        UnauthorizedException ex = assertThrows(UnauthorizedException.class, () -> verifier.verify("future-iat-token"));
        assertTrue(ex.getMessage().contains("issued-at"));
    }

    @Test
    @DisplayName("9. Missing subject or email throws UnauthorizedException")
    void testMissingClaims() throws Exception {
        long now = Instant.now().getEpochSecond();
        GoogleIdToken idTokenNoSub = buildGoogleIdToken(
                "https://accounts.google.com",
                TEST_CLIENT_ID,
                "",
                "nosub@gmail.com",
                true,
                now + 3600,
                now,
                "No Sub",
                null,
                null,
                null
        );
        when(mockIdTokenVerifier.verify("nosub-token")).thenReturn(idTokenNoSub);

        assertThrows(UnauthorizedException.class, () -> verifier.verify("nosub-token"));
    }

    @Test
    @DisplayName("10. Missing server GOOGLE_CLIENT_ID fails closed with UnauthorizedException")
    void testMissingClientIdFailsClosed() {
        GoogleTokenVerifierImpl unconfigured = new GoogleTokenVerifierImpl("", mockIdTokenVerifier);
        assertThrows(UnauthorizedException.class, () -> unconfigured.verify("any.token.here"));
    }

    @Test
    @DisplayName("11. Cryptographic GeneralSecurityException and network IOException map safely to UnauthorizedException")
    void testSecurityAndIoExceptions() throws Exception {
        when(mockIdTokenVerifier.verify("bad-sig")).thenThrow(new GeneralSecurityException("Bad signature"));
        when(mockIdTokenVerifier.verify("io-fail")).thenThrow(new IOException("Network timeout"));

        assertThrows(UnauthorizedException.class, () -> verifier.verify("bad-sig"));
        assertThrows(UnauthorizedException.class, () -> verifier.verify("io-fail"));
    }
}
