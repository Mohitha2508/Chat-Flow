package com.chatflow.repository;

import com.chatflow.entity.Conversation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

public interface ConversationRepository extends JpaRepository<Conversation, Long> {

    Optional<Conversation> findByDirectKey(String directKey);

    /** Takes the row lock up front (before the message INSERT's FK check) to avoid S->X lock-upgrade deadlocks. */
    @Modifying
    @Query("update Conversation c set c.lastMessageAt = :ts where c.id = :id")
    int touchLastMessage(@Param("id") long id, @Param("ts") Instant ts);
}
