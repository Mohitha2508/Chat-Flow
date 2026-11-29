package com.chatflow.repository;

import com.chatflow.entity.MessageReport;
import com.chatflow.entity.ReportStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MessageReportRepository extends JpaRepository<MessageReport, Long> {

    boolean existsByMessageIdAndReporterId(Long messageId, Long reporterId);

    long countByStatus(ReportStatus status);

    @Query(value = """
            select r from MessageReport r join fetch r.reporter join fetch r.message m join fetch m.sender
            where (:status is null or r.status = :status)
            """,
            countQuery = "select count(r) from MessageReport r where (:status is null or r.status = :status)")
    Page<MessageReport> findByStatusFetched(@Param("status") ReportStatus status, Pageable pageable);
}
