package com.chatflow.repository;

import com.chatflow.entity.ChatRoom;
import com.chatflow.entity.RoomVisibility;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface ChatRoomRepository extends JpaRepository<ChatRoom, Long> {

    @Query("select r from ChatRoom r join fetch r.owner where r.id = :id and r.deletedAt is null")
    Optional<ChatRoom> findActive(@Param("id") long id);

    boolean existsByNameIgnoreCaseAndDeletedAtIsNull(String name);

    /** Takes the row lock up front (before the message INSERT's FK check) to avoid S->X lock-upgrade deadlocks. */
    @org.springframework.data.jpa.repository.Modifying
    @Query("update ChatRoom r set r.lastMessageAt = :ts where r.id = :id and r.deletedAt is null")
    int touchLastMessage(@Param("id") long id, @Param("ts") java.time.Instant ts);

    long countByDeletedAtIsNull();

    /** Rooms the user can discover: every public room, plus private rooms the user belongs to. */
    @Query(value = """
            select r from ChatRoom r join fetch r.owner
            where r.deletedAt is null
              and (r.visibility = :pub or exists (select 1 from RoomMember m where m.room = r and m.user.id = :uid))
              and (:q is null or lower(r.name) like :q escape '!' or lower(r.description) like :q escape '!')
            """,
            countQuery = """
            select count(r) from ChatRoom r
            where r.deletedAt is null
              and (r.visibility = :pub or exists (select 1 from RoomMember m where m.room = r and m.user.id = :uid))
              and (:q is null or lower(r.name) like :q escape '!' or lower(r.description) like :q escape '!')
            """)
    Page<ChatRoom> discover(@Param("uid") long userId, @Param("q") String q,
                            @Param("pub") RoomVisibility pub, Pageable pageable);
}
