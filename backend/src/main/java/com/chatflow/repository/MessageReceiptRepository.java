package com.chatflow.repository;

import com.chatflow.entity.MessageReceipt;
import com.chatflow.entity.MessageStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface MessageReceiptRepository extends JpaRepository<MessageReceipt, Long> {

    Optional<MessageReceipt> findByMessageIdAndUserId(Long messageId, Long userId);

    long countByMessageIdAndStatusIn(Long messageId, Collection<MessageStatus> statuses);

    @Query("select r from MessageReceipt r join fetch r.user where r.message.id = :mid order by r.id asc")
    List<MessageReceipt> findForMessage(@Param("mid") long messageId);

    List<MessageReceipt> findByUserIdAndMessageIdIn(Long userId, Collection<Long> messageIds);

    /** Receipt counts per (message, status) for a batch of messages: one grouped query for the aggregator. */
    @Query("""
            select r.message.id, r.status, count(r) from MessageReceipt r
            where r.message.id in :ids group by r.message.id, r.status
            """)
    List<Object[]> countByMessageAndStatus(@Param("ids") Collection<Long> messageIds);
}
