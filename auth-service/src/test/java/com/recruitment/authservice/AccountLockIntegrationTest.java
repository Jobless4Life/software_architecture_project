package com.recruitment.authservice;

import com.recruitment.authservice.domain.AccountStatus;
import com.recruitment.authservice.domain.IdentityProvider;
import com.recruitment.authservice.domain.User;
import com.recruitment.authservice.domain.UserRole;
import com.recruitment.authservice.dto.LoginRequest;
import com.recruitment.authservice.exception.InvalidCredentialsException;
import com.recruitment.authservice.repository.LoginAttemptRepository;
import com.recruitment.authservice.repository.UserRepository;
import com.recruitment.authservice.service.AuthService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * QAS-02 against a database. The test is not transactional on purpose: each login must commit
 * or roll back by itself, as it does in production.
 */
@SpringBootTest
class AccountLockIntegrationTest {

    private static final String EMAIL = "lock.test@example.com";
    private static final String PASSWORD = "password123";

    @Autowired
    private AuthService authService;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private LoginAttemptRepository loginAttemptRepository;
    @Autowired
    private PasswordEncoder passwordEncoder;

    @BeforeEach
    void createUser() {
        loginAttemptRepository.deleteAll();
        userRepository.findByEmailIgnoreCaseAndDeletedAtIsNull(EMAIL).ifPresent(userRepository::delete);
        User user = new User();
        user.setEmail(EMAIL);
        user.setFirstName("Lock");
        user.setLastName("Test");
        user.setRole(UserRole.HR);
        user.setAccountStatus(AccountStatus.ACTIVE);
        user.setIdentityProvider(IdentityProvider.LOCAL);
        user.setPasswordHash(passwordEncoder.encode(PASSWORD));
        userRepository.save(user);
    }

    @Test
    void fiveFailedLoginsAreSavedAndLockTheAccountForFifteenMinutes() {
        failLogins(5);

        assertEquals(5, loginAttemptRepository.count());
        Instant lockedUntil = storedUser().getLockedUntil();
        assertNotNull(lockedUntil);
        assertTrue(lockedUntil.isAfter(Instant.now().plus(14, ChronoUnit.MINUTES)));
        assertTrue(lockedUntil.isBefore(Instant.now().plus(16, ChronoUnit.MINUTES)));
        assertThrows(InvalidCredentialsException.class,
                () -> authService.login(new LoginRequest(EMAIL, PASSWORD)));
    }

    @Test
    void fourFailedLoginsDoNotLockTheAccount() {
        failLogins(4);

        assertEquals(4, loginAttemptRepository.count());
        assertNull(storedUser().getLockedUntil());
        assertNotNull(authService.login(new LoginRequest(EMAIL, PASSWORD)));
    }

    private void failLogins(int times) {
        for (int i = 0; i < times; i++) {
            assertThrows(InvalidCredentialsException.class,
                    () -> authService.login(new LoginRequest(EMAIL, "wrong-password")));
        }
    }

    private User storedUser() {
        return userRepository.findByEmailIgnoreCaseAndDeletedAtIsNull(EMAIL).orElseThrow();
    }
}
