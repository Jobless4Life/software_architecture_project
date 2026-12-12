package com.recruitment.authservice.repository;

import com.recruitment.authservice.domain.LoginAttempt;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface LoginAttemptRepository extends JpaRepository<LoginAttempt, UUID> {

    long countByEmailIgnoreCaseAndAttemptedAtAfter(String email, Instant after);

    List<LoginAttempt> findAllByOrderByAttemptedAtDesc();
}
