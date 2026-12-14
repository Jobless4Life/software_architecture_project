package com.recruitment.applicationservice.repository;

import com.recruitment.applicationservice.domain.PendingHire;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface PendingHireRepository extends JpaRepository<PendingHire, UUID> {

    @Query("select p.applicationId from PendingHire p where p.claimedUntil <= :now order by p.createdAt asc")
    List<UUID> findUnclaimedApplicationIds(@Param("now") Instant now);
}
