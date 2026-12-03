package com.smarttravel.modules.auth.service;

import com.smarttravel.common.exception.BadRequestException;
import com.smarttravel.common.exception.DuplicateResourceException;
import com.smarttravel.common.exception.ForbiddenException;
import com.smarttravel.common.exception.ResourceNotFoundException;
import com.smarttravel.common.exception.UnauthorizedException;
import com.smarttravel.common.security.JwtTokenProvider;
import com.smarttravel.common.security.SecurityUtils;
import com.smarttravel.modules.auth.dto.AuthResponse;
import com.smarttravel.modules.auth.dto.ChangePasswordRequest;
import com.smarttravel.modules.auth.dto.DeleteAccountRequest;
import com.smarttravel.modules.auth.dto.LoginRequest;
import com.smarttravel.modules.auth.dto.RegisterRequest;
import com.smarttravel.modules.auth.dto.UpdateProfileRequest;
import com.smarttravel.modules.auth.dto.UserResponse;
import com.smarttravel.modules.auth.mapper.AuthMapper;
import com.smarttravel.modules.user.model.AccountStatus;
import com.smarttravel.modules.user.model.Role;
import com.smarttravel.modules.user.model.User;
import com.smarttravel.modules.user.model.UserPreferences;
import com.smarttravel.modules.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Production implementation of AuthService with BCrypt password hashing,
 * normalized email validation, RBAC claims, audit tracking, profile management,
 * password change verification, and account deletion workflows.
 */
@Service
public class AuthServiceImpl implements AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthServiceImpl.class);

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final GoogleTokenVerifier googleTokenVerifier;

    public AuthServiceImpl(UserRepository userRepository,
                           PasswordEncoder passwordEncoder,
                           JwtTokenProvider jwtTokenProvider) {
        this(userRepository, passwordEncoder, jwtTokenProvider, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public AuthServiceImpl(UserRepository userRepository,
                           PasswordEncoder passwordEncoder,
                           JwtTokenProvider jwtTokenProvider,
                           GoogleTokenVerifier googleTokenVerifier) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtTokenProvider = jwtTokenProvider;
        this.googleTokenVerifier = googleTokenVerifier;
    }

    @Override
    public AuthResponse authenticateWithGoogle(com.smarttravel.modules.auth.dto.GoogleLoginRequest request) {
        if (request == null || request.getCredential() == null || request.getCredential().isBlank()) {
            throw new BadRequestException("Google ID token credential is required.");
        }

        com.smarttravel.modules.auth.dto.GoogleTokenPayload payload = googleTokenVerifier.verify(request.getCredential());
        if (!payload.emailVerified()) {
            throw new UnauthorizedException("Google account email address must be verified.");
        }
        String normalizedEmail = normalizeEmail(payload.email());

        // 1. Safe Lookup: Search by verified Google subject ID
        User user = userRepository.findByGoogleSubject(payload.subject())
                .orElse(null);

        boolean requiresSyncSave = false;

        // 2. If not found by googleSubject, search by verified normalized email
        if (user == null) {
            user = userRepository.findByNormalizedEmail(normalizedEmail)
                    .or(() -> userRepository.findByEmail(payload.email().trim()))
                    .orElse(null);

            if (user != null) {
                validateAccountStatus(user, "Google login");
                if (user.getGoogleSubject() != null && !user.getGoogleSubject().isBlank()
                        && !user.getGoogleSubject().equals(payload.subject())) {
                    log.warn("Google login rejected: subject mismatch for existing user ID: {}", user.getId());
                    throw new UnauthorizedException("This email is already linked to a different Google account.");
                }
                // Link Google Identity to existing verified user, preserving existing roles
                log.info("Linking Google subject to existing user ID: {}", user.getId());
                user.setGoogleSubject(payload.subject());
                if (payload.pictureUrl() != null && (user.getAvatarUrl() == null || user.getAvatarUrl().isBlank())) {
                    user.setAvatarUrl(payload.pictureUrl());
                }
                user.setEmailVerified(true);
                user.setUpdatedAt(Instant.now());
                requiresSyncSave = true;
            } else {
                // 3. Register new Google user with secure random password hash and ROLE_USER only
                log.info("Creating new Google user for email: {}", normalizedEmail);
                Set<Role> defaultRoles = new HashSet<>();
                defaultRoles.add(Role.ROLE_USER);

                String randomPasswordHash = passwordEncoder.encode(java.util.UUID.randomUUID().toString());

                user = User.builder()
                        .fullName(payload.name())
                        .firstName(payload.firstName())
                        .lastName(payload.lastName())
                        .email(payload.email().trim())
                        .normalizedEmail(normalizedEmail)
                        .passwordHash(randomPasswordHash)
                        .authProvider(com.smarttravel.modules.user.model.AuthProvider.GOOGLE)
                        .googleSubject(payload.subject())
                        .avatarUrl(payload.pictureUrl())
                        .roles(defaultRoles)
                        .accountStatus(AccountStatus.ACTIVE)
                        .active(true)
                        .emailVerified(true)
                        .preferences(new UserPreferences())
                        .createdAt(Instant.now())
                        .updatedAt(Instant.now())
                        .build();
                requiresSyncSave = true;
            }
        } else {
            validateAccountStatus(user, "Google login");
        }

        boolean rememberMe = request.isRememberMe();
        user.setLastLoginAt(Instant.now());
        User savedUser;
        if (requiresSyncSave || user.getId() == null) {
            savedUser = userRepository.save(user);
        } else {
            savedUser = user;
            User finalUser = user;
            java.util.concurrent.CompletableFuture.runAsync(() -> {
                try {
                    userRepository.save(finalUser);
                } catch (Exception ex) {
                    log.warn("Async lastLoginAt save failed for Google user {}: {}", finalUser.getId(), ex.getMessage());
                }
            });
        }

        log.info("Google user authenticated successfully with ID: {} (rememberMe: {})", savedUser.getId(), rememberMe);

        return buildAuthResponse(savedUser, rememberMe);
    }

    @Override
    public UserResponse register(RegisterRequest request) {
        String normalizedEmail = normalizeEmail(request.getEmail());

        if (userRepository.existsByNormalizedEmail(normalizedEmail) || userRepository.existsByEmail(request.getEmail().trim())) {
            log.warn("Registration failed: Email '{}' already exists", normalizedEmail);
            throw new DuplicateResourceException("User", "email", request.getEmail());
        }

        if (request.getConfirmPassword() != null && !request.getPassword().equals(request.getConfirmPassword())) {
            log.warn("Registration failed: Password and confirm password mismatch for '{}'", normalizedEmail);
            throw new BadRequestException("Passwords do not match.");
        }

        String passwordHash = passwordEncoder.encode(request.getPassword());

        Set<Role> defaultRoles = new HashSet<>();
        defaultRoles.add(Role.ROLE_USER);

        String phoneNumber = request.getPhoneNumber() != null ? request.getPhoneNumber() : request.getPhone();

        User user = User.builder()
                .fullName(request.getFullName())
                .firstName(request.getFirstName())
                .lastName(request.getLastName())
                .email(request.getEmail().trim())
                .normalizedEmail(normalizedEmail)
                .phoneNumber(phoneNumber)
                .passwordHash(passwordHash)
                .roles(defaultRoles)
                .accountStatus(AccountStatus.ACTIVE)
                .active(true)
                .emailVerified(true)
                .preferences(new UserPreferences())
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();

        User savedUser = userRepository.save(user);
        log.info("User registered successfully with ID: {} and email: {}", savedUser.getId(), normalizedEmail);

        return AuthMapper.toUserResponse(savedUser);
    }

    @Override
    public AuthResponse login(LoginRequest request) {
        String normalizedEmail = normalizeEmail(request.getEmail());

        User user = userRepository.findByNormalizedEmail(normalizedEmail)
                .or(() -> userRepository.findByEmail(request.getEmail().trim()))
                .orElseThrow(() -> {
                    log.warn("Login failed: Unknown email '{}'", normalizedEmail);
                    return new UnauthorizedException("Invalid email or password");
                });

        if (!passwordEncoder.matches(request.getPassword(), user.getPasswordHash())) {
            log.warn("Login failed: Bad credentials for user ID: {}", user.getId());
            throw new UnauthorizedException("Invalid email or password");
        }

        validateAccountStatus(user, "Login");

        boolean rememberMe = request.isRememberMe();

        user.setLastLoginAt(Instant.now());
        User userToSave = user;
        java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                userRepository.save(userToSave);
            } catch (Exception ex) {
                log.warn("Async lastLoginAt update failed for user {}: {}", userToSave.getId(), ex.getMessage());
            }
        });

        log.info("User logged in successfully with ID: {} (rememberMe: {})", user.getId(), rememberMe);

        return buildAuthResponse(user, rememberMe);
    }

    @Override
    public AuthResponse refreshToken(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank() || !jwtTokenProvider.isRefreshToken(refreshToken)) {
            throw new UnauthorizedException("Invalid or expired refresh token");
        }

        String userId = jwtTokenProvider.getUserIdFromToken(refreshToken);
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new UnauthorizedException("User account no longer exists"));

        validateAccountStatus(user, "Token refresh");
        boolean rememberMe = jwtTokenProvider.isRememberMeToken(refreshToken);
        log.info("JWT tokens refreshed for user ID: {} (rememberMe: {})", user.getId(), rememberMe);
        return buildAuthResponse(user, rememberMe);
    }

    private AuthResponse buildAuthResponse(User user, boolean rememberMe) {
        List<String> roles = user.getRoles() != null
                ? user.getRoles().stream().map(Role::name).collect(Collectors.toList())
                : List.of("ROLE_USER");

        String accessToken = jwtTokenProvider.generateTokenFromUserIdAndEmail(
                user.getId(),
                user.getEmail(),
                roles,
                rememberMe
        );
        String refreshToken = jwtTokenProvider.generateRefreshToken(
                user.getId(),
                user.getEmail(),
                roles,
                rememberMe
        );

        return AuthResponse.builder()
                .accessToken(accessToken)
                .refreshToken(refreshToken)
                .tokenType("Bearer")
                .expiresIn(jwtTokenProvider.getJwtExpirationMs(rememberMe))
                .user(AuthMapper.toUserSummaryDto(user))
                .build();
    }

    @Override
    public UserResponse getCurrentUser() {
        String userId = SecurityUtils.getCurrentUserId()
                .orElseThrow(() -> new UnauthorizedException("Full authentication is required to access this resource"));

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User", "id", userId));

        return AuthMapper.toUserResponse(user);
    }

    @Override
    public UserResponse updateProfile(UpdateProfileRequest request) {
        String userId = SecurityUtils.getCurrentUserId()
                .orElseThrow(() -> new UnauthorizedException("Full authentication is required to access this resource"));

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User", "id", userId));

        if (user.getAccountStatus() == AccountStatus.DELETED || !user.isActive()) {
            throw new ForbiddenException("Cannot update an inactive or deleted account.");
        }

        if (request.getFullName() != null && !request.getFullName().isBlank()) {
            user.setFullName(request.getFullName().trim());
        }
        if (request.getFirstName() != null) {
            user.setFirstName(request.getFirstName().trim());
        }
        if (request.getLastName() != null) {
            user.setLastName(request.getLastName().trim());
        }
        if (request.getPhoneNumber() != null) {
            user.setPhoneNumber(request.getPhoneNumber().trim());
            user.setPhone(request.getPhoneNumber().trim());
        }
        if (request.getPreferences() != null) {
            user.setPreferences(request.getPreferences());
        }

        user.setUpdatedAt(Instant.now());
        User savedUser = userRepository.save(user);

        log.info("User profile updated successfully for user ID: {}", userId);
        return AuthMapper.toUserResponse(savedUser);
    }

    @Override
    public void changePassword(ChangePasswordRequest request) {
        String userId = SecurityUtils.getCurrentUserId()
                .orElseThrow(() -> new UnauthorizedException("Full authentication is required to access this resource"));

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User", "id", userId));

        if (user.getAccountStatus() == AccountStatus.DELETED || !user.isActive()) {
            throw new ForbiddenException("Cannot change password for an inactive or deleted account.");
        }

        if (!passwordEncoder.matches(request.getCurrentPassword(), user.getPasswordHash())) {
            log.warn("Password change failed: Current password mismatch for user ID: {}", userId);
            throw new BadRequestException("Current password is incorrect.");
        }

        if (request.getConfirmPassword() != null && !request.getNewPassword().equals(request.getConfirmPassword())) {
            throw new BadRequestException("New password and confirm password do not match.");
        }

        String newPasswordHash = passwordEncoder.encode(request.getNewPassword());
        user.setPasswordHash(newPasswordHash);
        user.setUpdatedAt(Instant.now());
        userRepository.save(user);

        log.info("Password changed successfully for user ID: {}", userId);
    }

    @Override
    public void deleteAccount(DeleteAccountRequest request) {
        String userId = SecurityUtils.getCurrentUserId()
                .orElseThrow(() -> new UnauthorizedException("Full authentication is required to access this resource"));

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User", "id", userId));

        if (user.getAccountStatus() == AccountStatus.DELETED) {
            log.info("Account is already deleted for user ID: {}", userId);
            return;
        }

        // Require provider-appropriate re-authentication before destructive account deletion.
        if (user.getAuthProvider() == com.smarttravel.modules.user.model.AuthProvider.GOOGLE) {
            if (request == null || request.getGoogleCredential() == null
                    || request.getGoogleCredential().isBlank() || googleTokenVerifier == null) {
                throw new UnauthorizedException("A fresh Google sign-in is required to delete this account.");
            }

            com.smarttravel.modules.auth.dto.GoogleTokenPayload identity =
                    googleTokenVerifier.verify(request.getGoogleCredential());
            boolean sameGoogleIdentity = identity != null
                    && identity.emailVerified()
                    && user.getGoogleSubject() != null
                    && user.getGoogleSubject().equals(identity.subject())
                    && normalizeEmail(user.getEmail()).equals(normalizeEmail(identity.email()));

            if (!sameGoogleIdentity) {
                log.warn("Account deletion rejected: Google re-authentication did not match the linked identity for user ID: {}", userId);
                throw new UnauthorizedException("Google re-authentication failed. Sign in with the Google account linked to this profile.");
            }
        } else if (request == null || request.getPassword() == null || request.getPassword().isBlank()
                || user.getPasswordHash() == null || user.getPasswordHash().isBlank()
                || !passwordEncoder.matches(request.getPassword(), user.getPasswordHash())) {
            log.warn("Account deletion rejected: password re-authentication failed for user ID: {}", userId);
            throw new UnauthorizedException("Current password is required to delete this account.");
        }

        // Securely anonymize user data while preserving audit-safe entity references
        user.setFullName("Deleted User");
        user.setFirstName("Deleted");
        user.setLastName("User");
        user.setPhoneNumber(null);
        user.setPhone(null);
        user.setPreferences(new UserPreferences());
        user.setAccountStatus(AccountStatus.DELETED);
        user.setActive(false);
        user.setUpdatedAt(Instant.now());

        userRepository.save(user);
        log.warn("User account permanently deactivated and deleted for user ID: {} (Reason: {})",
                userId, request != null ? request.getReason() : "User Requested Deletion");
    }

    private void validateAccountStatus(User user, String context) {
        if (user.getAccountStatus() == AccountStatus.DELETED) {
            log.warn("{} rejected: Deleted account ID: {}", context, user.getId());
            throw new ForbiddenException("This account has been deleted. Please register for a new account.");
        }
        if (user.getAccountStatus() == AccountStatus.SUSPENDED) {
            log.warn("{} rejected: Suspended account ID: {}", context, user.getId());
            throw new ForbiddenException("Account has been suspended. Please contact support.");
        }
        if (user.getAccountStatus() == AccountStatus.INACTIVE || !user.isActive()) {
            log.warn("{} rejected: Inactive account ID: {}", context, user.getId());
            throw new ForbiddenException("Account is inactive. Please contact support.");
        }
    }

    private String normalizeEmail(String email) {
        if (email == null) {
            return "";
        }
        return email.trim().toLowerCase(Locale.ROOT);
    }

    @Override
    public com.smarttravel.modules.user.model.UserPreferences getUserPreferences() {
        String userId = SecurityUtils.getCurrentUserId()
                .orElseThrow(() -> new UnauthorizedException("Full authentication is required to access this resource"));

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User", "id", userId));

        return user.getPreferences() != null ? user.getPreferences() : new com.smarttravel.modules.user.model.UserPreferences();
    }

    @Override
    public com.smarttravel.modules.user.model.UserPreferences updateUserPreferences(com.smarttravel.modules.user.model.UserPreferences preferences) {
        String userId = SecurityUtils.getCurrentUserId()
                .orElseThrow(() -> new UnauthorizedException("Full authentication is required to access this resource"));

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User", "id", userId));

        if (user.getAccountStatus() == AccountStatus.DELETED || !user.isActive()) {
            throw new ForbiddenException("Cannot update preferences for an inactive or deleted account.");
        }

        user.setPreferences(preferences != null ? preferences : new com.smarttravel.modules.user.model.UserPreferences());
        user.setUpdatedAt(Instant.now());
        userRepository.save(user);

        log.info("Travel preferences updated successfully for user ID: {}", userId);
        return user.getPreferences();
    }
}
