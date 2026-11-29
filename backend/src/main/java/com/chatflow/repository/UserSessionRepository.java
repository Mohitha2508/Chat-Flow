package com.chatflow.repository;

import com.chatflow.entity.UserSession;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

public interface UserSessionRepository extends JpaRepository<UserSession, Long> {

    Optional<UserSession> findByWsSessionId(String wsSessionId);

    long countByConnectedAtAfter(Instant since);

    /** On startup, any connection still marked open belongs to a previous process and is closed. */
    @Modifying
    @Query("""
            update UserSession s set s.disconnectedAt = :now, s.closeReason = 'SERVER_RESTART'
            where s.disconnectedAt is null
            """)
    int closeDangling(@Param("now") Instant now);
}
