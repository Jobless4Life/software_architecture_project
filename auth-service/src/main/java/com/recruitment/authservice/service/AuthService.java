package com.recruitment.authservice.service;

import com.recruitment.authservice.domain.AccountStatus;
import com.recruitment.authservice.domain.IdentityProvider;
import com.recruitment.authservice.domain.LoginAttempt;
import com.recruitment.authservice.domain.RefreshToken;
import com.recruitment.authservice.domain.User;
import com.recruitment.authservice.domain.UserRole;
import com.recruitment.authservice.dto.AuthResponse;
import com.recruitment.authservice.dto.LoginAttemptListResponse;
import com.recruitment.authservice.dto.LoginAttemptResponse;
import com.recruitment.authservice.dto.LoginRequest;
import com.recruitment.authservice.dto.RegisterRequest;
import com.recruitment.authservice.dto.UserListResponse;
import com.recruitment.authservice.dto.UserResponse;
import com.recruitment.authservice.dto.UpdateManagedUserRequest;
import com.recruitment.authservice.exception.BadRequestException;
import com.recruitment.authservice.exception.EmailAlreadyExistsException;
import com.recruitment.authservice.exception.InvalidCredentialsException;
import com.recruitment.authservice.exception.InvalidRefreshTokenException;
import com.recruitment.authservice.exception.UserNotFoundException;
import com.recruitment.authservice.security.UserPrincipal;
import com.recruitment.authservice.repository.LoginAttemptRepository;
import com.recruitment.authservice.repository.RefreshTokenRepository;
import com.recruitment.authservice.repository.UserRepository;
import com.recruitment.authservice.security.JwtService;
import com.recruitment.authservice.security.LdapAuthenticator;
import com.recruitment.authservice.security.LdapUserProvisioner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.UUID;

@Service
public class AuthService {

    private static final int LOCK_AFTER_FAILURES = 5;
    private static final int FAILURE_WINDOW_MINUTES = 10;
    private static final int LOCK_MINUTES = 15;

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final LoginAttemptRepository loginAttemptRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final LdapAuthenticator ldapAuthenticator;
    private final LdapUserProvisioner ldapUserProvisioner;

    public AuthService(
            UserRepository userRepository,
            RefreshTokenRepository refreshTokenRepository,
            LoginAttemptRepository loginAttemptRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            LdapAuthenticator ldapAuthenticator,
            LdapUserProvisioner ldapUserProvisioner
    ) {
        this.userRepository = userRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.loginAttemptRepository = loginAttemptRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.ldapAuthenticator = ldapAuthenticator;
        this.ldapUserProvisioner = ldapUserProvisioner;
    }

    @Transactional
    public UserResponse register(RegisterRequest request, UserRole role) {
        String email = request.email().trim().toLowerCase();
        if (userRepository.existsByEmailIgnoreCaseAndDeletedAtIsNull(email)) {
            throw new EmailAlreadyExistsException(email);
        }

        User user = new User();
        user.setEmail(email);
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setFirstName(request.firstName().trim());
        user.setLastName(request.lastName().trim());
        user.setRole(role);
        user.setAccountStatus(AccountStatus.ACTIVE);
        user.setIdentityProvider(IdentityProvider.LOCAL);
        user = userRepository.save(user);

        return UserResponse.from(user);
    }

    @Transactional
    public UserResponse registerLdap(RegisterRequest request, UserRole role) {
        String email = request.email().trim().toLowerCase();
        if (userRepository.existsByEmailIgnoreCaseAndDeletedAtIsNull(email)) {
            throw new EmailAlreadyExistsException(email);
        }

        String ldapDn = ldapUserProvisioner.createUser(
                email,
                request.password(),
                request.firstName(),
                request.lastName()
        );

        try {
            User user = new User();
            user.setEmail(email);
            user.setPasswordHash(null);
            user.setFirstName(request.firstName().trim());
            user.setLastName(request.lastName().trim());
            user.setRole(role);
            user.setAccountStatus(AccountStatus.ACTIVE);
            user.setIdentityProvider(IdentityProvider.LDAP);
            user.setLdapDn(ldapDn);
            user = userRepository.save(user);
            return UserResponse.from(user);
        } catch (RuntimeException ex) {
            ldapUserProvisioner.deleteUser(ldapDn);
            throw ex;
        }
    }

    @Transactional(noRollbackFor = InvalidCredentialsException.class)
    public AuthResponse login(LoginRequest request) {
        String email = request.email().trim().toLowerCase();
        User user = userRepository.findByEmailIgnoreCaseAndDeletedAtIsNull(email).orElse(null);
        if (user != null && isLocked(user)) {
            recordFailure(email);
            throw new InvalidCredentialsException();
        }
        try {
            if (user == null || user.getAccountStatus() != AccountStatus.ACTIVE) {
                throw new InvalidCredentialsException();
            }
            if (user.getIdentityProvider() == IdentityProvider.LOCAL) {
                authenticateLocal(user, request.password());
            } else if (user.getIdentityProvider() == IdentityProvider.LDAP) {
                authenticateLdap(user, request.password());
            } else {
                throw new InvalidCredentialsException();
            }
        } catch (InvalidCredentialsException ex) {
            recordFailure(email);
            if (user != null) {
                lockIfNeeded(user, email);
            }
            throw ex;
        }
        return issueTokens(user);
    }

    @Transactional(readOnly = true)
    public LoginAttemptListResponse listLoginAttempts() {
        return new LoginAttemptListResponse(
                loginAttemptRepository.findAllByOrderByAttemptedAtDesc().stream()
                        .map(attempt -> new LoginAttemptResponse(attempt.getEmail(), attempt.getAttemptedAt()))
                        .toList()
        );
    }

    @Transactional
    public AuthResponse refresh(String refreshToken) {
        RefreshToken stored = refreshTokenRepository.findByTokenHash(hashToken(refreshToken))
                .orElseThrow(InvalidRefreshTokenException::new);

        if (stored.getExpiresAt().isBefore(Instant.now())) {
            refreshTokenRepository.delete(stored);
            throw new InvalidRefreshTokenException();
        }

        User user = stored.getUser();
        if (user.getDeletedAt() != null || user.getAccountStatus() != AccountStatus.ACTIVE) {
            refreshTokenRepository.delete(stored);
            throw new InvalidRefreshTokenException();
        }

        refreshTokenRepository.delete(stored);
        return issueTokens(user);
    }

    @Transactional
    public void logout(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            return;
        }
        refreshTokenRepository.deleteByTokenHash(hashToken(refreshToken));
    }

    @Transactional(readOnly = true)
    public UserResponse getById(UUID id) {
        User user = userRepository.findByIdAndDeletedAtIsNull(id)
                .orElseThrow(() -> new UserNotFoundException(id));
        return UserResponse.from(user);
    }

    @Transactional(readOnly = true)
    public UserListResponse listUsers(UserRole role) {
        var users = role == null
                ? userRepository.findByDeletedAtIsNullOrderByLastNameAscFirstNameAsc()
                : userRepository.findByRoleAndDeletedAtIsNullOrderByLastNameAscFirstNameAsc(role);
        return new UserListResponse(users.stream().map(UserResponse::from).toList());
    }

    @Transactional
    public UserResponse updateManagedUser(UUID targetId, UpdateManagedUserRequest request, UserPrincipal actor) {
        if (actor.getId().equals(targetId)) {
            throw new BadRequestException("You cannot change your own role or status");
        }

        User target = userRepository.findByIdAndDeletedAtIsNull(targetId)
                .orElseThrow(() -> new UserNotFoundException(targetId));

        if (target.getRole() == UserRole.ADMIN) {
            throw new BadRequestException("Admin accounts cannot be modified");
        }

        UserRole newRole = request.role();
        if (newRole != UserRole.HR && newRole != UserRole.INTERVIEWER) {
            throw new BadRequestException("Role can only be HR or INTERVIEWER");
        }

        AccountStatus newStatus = request.accountStatus();
        boolean disabling = newStatus == AccountStatus.DISABLED
                && target.getAccountStatus() == AccountStatus.ACTIVE;

        target.setRole(newRole);
        target.setAccountStatus(newStatus);
        userRepository.save(target);

        if (disabling) {
            refreshTokenRepository.deleteByUser_Id(target.getId());
        }

        return UserResponse.from(target);
    }

    public UserResponse toUserResponse(User user) {
        return UserResponse.from(user);
    }

    private void recordFailure(String email) {
        LoginAttempt attempt = new LoginAttempt();
        attempt.setEmail(email);
        attempt.setAttemptedAt(Instant.now());
        loginAttemptRepository.save(attempt);
    }

    private void lockIfNeeded(User user, String email) {
        Instant windowStart = Instant.now().minus(FAILURE_WINDOW_MINUTES, ChronoUnit.MINUTES);
        long failures = loginAttemptRepository.countByEmailIgnoreCaseAndAttemptedAtAfter(email, windowStart);
        if (failures >= LOCK_AFTER_FAILURES) {
            user.setLockedUntil(Instant.now().plus(LOCK_MINUTES, ChronoUnit.MINUTES));
            userRepository.save(user);
        }
    }

    private static boolean isLocked(User user) {
        return user.getLockedUntil() != null && user.getLockedUntil().isAfter(Instant.now());
    }

    private void authenticateLocal(User user, String password) {
        if (user.getPasswordHash() == null || !passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new InvalidCredentialsException();
        }
    }

    private void authenticateLdap(User user, String password) {
        if (!ldapAuthenticator.authenticate(user.getLdapDn(), password)) {
            throw new InvalidCredentialsException();
        }
    }

    private AuthResponse issueTokens(User user) {
        String refreshToken = newToken();
        RefreshToken stored = new RefreshToken();
        stored.setUser(user);
        stored.setTokenHash(hashToken(refreshToken));
        stored.setExpiresAt(Instant.now().plusMillis(jwtService.getRefreshExpirationMs()));
        refreshTokenRepository.save(stored);

        return AuthResponse.of(jwtService.createToken(user), refreshToken);
    }

    private static String newToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private static String hashToken(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }
}

