package com.chatflow.repository;

import com.chatflow.entity.Attachment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface AttachmentRepository extends JpaRepository<Attachment, Long> {

    @Query("select a from Attachment a join fetch a.uploader where a.id = :id")
    Optional<Attachment> findWithUploader(@Param("id") long id);
}
