package com.taskflow.repository;

import com.taskflow.entity.PendingAction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface PendingActionRepository extends JpaRepository<PendingAction, UUID> {

    Optional<PendingAction> findByIdAndOwnerId(UUID id, UUID ownerId);

    /**
     * Moves a pending, unexpired action of the owner to {@code to} in one statement. Only one caller can win, so an
     * approval can never be applied twice (double click, replayed request).
     *
     * @return 1 if this call claimed the action, else 0
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update PendingAction a set a.status = :to, a.decidedAt = :now
            where a.id = :id and a.ownerId = :ownerId and a.status = 'PENDING' and a.expiresAt > :now
            """)
    int claim(@Param("id") UUID id, @Param("ownerId") UUID ownerId, @Param("to") String to, @Param("now") Instant now);

    @Modifying
    @Query("delete from PendingAction a where a.createdAt < :cutoff")
    int deleteCreatedBefore(@Param("cutoff") Instant cutoff);
}
