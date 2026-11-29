package com.chatflow.repository;

import com.chatflow.entity.RoomMember;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface RoomMemberRepository extends JpaRepository<RoomMember, Long> {

    Optional<RoomMember> findByRoomIdAndUserId(Long roomId, Long userId);

    boolean existsByRoomIdAndUserId(Long roomId, Long userId);

    long countByRoomId(Long roomId);

    /** Members of an active room; a soft-deleted room has no members for authorization purposes. */
    @Query("select m.user.id from RoomMember m where m.room.id = :rid and m.room.deletedAt is null")
    List<Long> findUserIds(@Param("rid") long roomId);

    @Query("select m from RoomMember m join fetch m.user u where m.room.id = :rid order by u.username asc")
    List<RoomMember> findMembers(@Param("rid") long roomId);

    @Query("""
            select m from RoomMember m join fetch m.room r join fetch r.owner
            where m.user.id = :uid and r.deletedAt is null
            order by r.lastMessageAt desc nulls last, r.id desc
            """)
    List<RoomMember> findMembershipsOfUser(@Param("uid") long userId);

    @Query("select m.room.id, count(m) from RoomMember m where m.room.id in :ids group by m.room.id")
    List<Object[]> countMembers(@Param("ids") Collection<Long> roomIds);

    /** Recipients a room message must reach to count as fully delivered/read. */
    @Query("""
            select count(m) from RoomMember m
            where m.room.id = :rid and m.user.id <> :senderId and m.createdAt <= :sentAt
            """)
    long countRecipients(@Param("rid") long roomId, @Param("senderId") long senderId, @Param("sentAt") Instant sentAt);

    @Modifying
    @Query("""
            update RoomMember m set m.lastReadMessageId = :mid
            where m.room.id = :rid and m.user.id = :uid and m.lastReadMessageId < :mid
            """)
    int advanceLastRead(@Param("rid") long roomId, @Param("uid") long userId, @Param("mid") long messageId);
}
