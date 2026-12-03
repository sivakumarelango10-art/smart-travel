package com.smarttravel.modules.auth.service;

import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import com.smarttravel.common.exception.UnauthorizedException;
import com.smarttravel.modules.auth.dto.GoogleTokenPayload;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Server-side Google ID Token Verifier implementing Google Identity Services token verification.
 * Strictly verifies cryptographic signatures against Google's public JWKs, issuer, audience,
 * expiration, issued-at time, subject, email, and email_verified status.
 */
@Component
public class GoogleTokenVerifierImpl implements GoogleTokenVerifier {

    private static final Logger log = LoggerFactory.getLogger(GoogleTokenVerifierImpl.class);

    private static final List<String> VALID_ISSUERS = Arrays.asList(
            "accounts.google.com",
            "https://accounts.google.com"
    );

    private static final long MAX_FUTURE_IAT_SKEW_SECONDS = 300L;

    @Value("${app.google.client-id:}")
    private String configuredClientId;

    private volatile GoogleIdTokenVerifier verifier;

    @Autowired
    public GoogleTokenVerifierImpl() {
    }

    /**
     * Package-private constructor for deterministic unit testing with a configured verifier.
     */
    GoogleTokenVerifierImpl(String configuredClientId, GoogleIdTokenVerifier verifier) {
        this.configuredClientId = configuredClientId;
        this.verifier = verifier;
    }

    private GoogleIdTokenVerifier getVerifier() {
        String trimmedClientId = configuredClientId != null ? configuredClientId.trim() : "";
        if (trimmedClientId.isEmpty()) {
            throw new UnauthorizedException("Google Sign-In is not configured on the server.");
        }

        GoogleIdTokenVerifier current = this.verifier;
        if (current == null) {
            synchronized (this) {
                if (this.verifier == null) {
                    this.verifier = new GoogleIdTokenVerifier.Builder(
                            new NetHttpTransport(),
                            GsonFactory.getDefaultInstance()
                    )
                            .setAudience(Collections.singletonList(trimmedClientId))
                            .setIssuers(VALID_ISSUERS)
                            .build();
                }
                current = this.verifier;
            }
        }
        return current;
    }

    @Override
    public GoogleTokenPayload verify(String idTokenString) {
        if (idTokenString == null || idTokenString.trim().isEmpty()) {
            throw new UnauthorizedException("Google ID token credential is required.");
        }

        String trimmedClientId = configuredClientId != null ? configuredClientId.trim() : "";
        if (trimmedClientId.isEmpty()) {
            log.error("Google Sign-In rejected: app.google.client-id is not configured.");
            throw new UnauthorizedException("Google Sign-In is not configured on the server.");
        }

        String token = idTokenString.trim();
        GoogleIdToken idToken;
        try {
            idToken = getVerifier().verify(token);
        } catch (GeneralSecurityException e) {
            log.warn("Google ID token cryptographic verification failed: {}", e.getMessage());
            throw new UnauthorizedException("Invalid Google ID token signature.");
        } catch (IOException e) {
            log.error("Failed to fetch Google public keys for ID token verification: {}", e.getMessage());
            throw new UnauthorizedException("Unable to verify Google ID token at this time. Please try again.");
        } catch (IllegalArgumentException e) {
            log.warn("Malformed Google ID token rejected: {}", e.getMessage());
            throw new UnauthorizedException("Invalid or malformed Google ID token.");
        }

        if (idToken == null) {
            throw new UnauthorizedException("Invalid, expired, or mismatched Google ID token.");
        }

        GoogleIdToken.Payload payload = idToken.getPayload();
        if (payload == null) {
            throw new UnauthorizedException("Google ID token payload is missing.");
        }

        String issuer = payload.getIssuer();
        if (issuer == null || !VALID_ISSUERS.contains(issuer)) {
            throw new UnauthorizedException("Invalid Google token issuer.");
        }

        if (!idToken.verifyAudience(Collections.singletonList(trimmedClientId))) {
            throw new UnauthorizedException("Google token audience mismatch.");
        }

        long nowSeconds = Instant.now().getEpochSecond();
        Long expSeconds = payload.getExpirationTimeSeconds();
        if (expSeconds == null || expSeconds < (nowSeconds - 60L)) {
            throw new UnauthorizedException("Google ID token has expired.");
        }

        Long iatSeconds = payload.getIssuedAtTimeSeconds();
        if (iatSeconds != null && iatSeconds > (nowSeconds + MAX_FUTURE_IAT_SKEW_SECONDS)) {
            throw new UnauthorizedException("Google ID token issued-at time is invalid.");
        }

        if (!Boolean.TRUE.equals(payload.getEmailVerified())) {
            throw new UnauthorizedException("Google account email address is not verified.");
        }

        return extractPayload(
                payload.getSubject(),
                payload.getEmail(),
                true,
                asString(payload.get("name")),
                asString(payload.get("given_name")),
                asString(payload.get("family_name")),
                asString(payload.get("picture"))
        );
    }

    private String asString(Object value) {
        return value instanceof String s ? s : null;
    }

    private GoogleTokenPayload extractPayload(String sub, String email, boolean emailVerified,
                                              String name, String givenName, String familyName, String picture) {
        if (sub == null || sub.trim().isEmpty()) {
            throw new UnauthorizedException("Missing Google subject identifier (sub).");
        }
        if (email == null || email.trim().isEmpty()) {
            throw new UnauthorizedException("Missing email in Google ID token.");
        }

        String fullName = name;
        if (fullName == null || fullName.trim().isEmpty()) {
            if (givenName != null || familyName != null) {
                fullName = ((givenName != null ? givenName : "") + " " + (familyName != null ? familyName : "")).trim();
            }
        }
        if (fullName == null || fullName.trim().isEmpty()) {
            fullName = email.split("@")[0];
        }

        return new GoogleTokenPayload(
                sub.trim(),
                email.trim(),
                emailVerified,
                fullName.trim(),
                givenName,
                familyName,
                picture
        );
    }
}
