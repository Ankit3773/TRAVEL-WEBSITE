package com.travel.travelapp.repository;

import com.travel.travelapp.entity.OtpChallenge;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface OtpChallengeRepository extends JpaRepository<OtpChallenge, UUID> {

    /** Row lock, so two parallel verify calls cannot both use (or both miscount) one challenge. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from OtpChallenge c where c.id = :id")
    Optional<OtpChallenge> findForUpdate(@Param("id") UUID id);

    /** A new code replaces any older open code for the same destination. */
    @Transactional
    @Modifying
    @Query("update OtpChallenge c set c.consumedAt = :now "
            + "where c.destination = :destination and c.id <> :keepId and c.consumedAt is null")
    int supersedeOpenChallenges(@Param("destination") String destination,
                                @Param("keepId") UUID keepId,
                                @Param("now") Instant now);

    @Transactional
    @Modifying
    @Query("delete from OtpChallenge c where c.createdAt < :cutoff")
    int deleteCreatedBefore(@Param("cutoff") Instant cutoff);
}
