package com.recruitment.candidateservice.repository;

import com.recruitment.candidateservice.domain.Tag;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface TagRepository extends JpaRepository<Tag, UUID> {

    Optional<Tag> findByNameIgnoreCase(String name);

    /**
     * Creates the tag unless another request created it first. Concurrent uploads that find the same
     * skill no longer fail on the unique key (found by the QAS-06 load test).
     */
    @Modifying
    @Query(value = "INSERT IGNORE INTO tags (id, name) VALUES (:id, :name)", nativeQuery = true)
    int insertIfAbsent(@Param("id") String id, @Param("name") String name);
}
