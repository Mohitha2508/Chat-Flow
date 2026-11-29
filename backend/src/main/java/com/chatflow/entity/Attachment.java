package com.chatflow.entity;

import jakarta.persistence.*;

@Entity
@Table(name = "attachments",
        uniqueConstraints = @UniqueConstraint(name = "uk_attachments_stored_name", columnNames = "stored_filename"),
        indexes = @Index(name = "idx_attachments_uploader", columnList = "uploader_id"))
public class Attachment extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "uploader_id", nullable = false, foreignKey = @ForeignKey(name = "fk_attachments_uploader"))
    private User uploader;

    /** Sanitised display name; never used as a filesystem path. */
    @Column(name = "original_filename", nullable = false, length = 200)
    private String originalFilename;

    /** Random server-generated name used on disk. */
    @Column(name = "stored_filename", nullable = false, length = 80)
    private String storedFilename;

    /** MIME type detected from file content (magic bytes), not from the extension. */
    @Column(name = "mime_type", nullable = false, length = 100)
    private String mimeType;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Column(name = "sha256", nullable = false, length = 64)
    private String sha256;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private AttachmentKind kind;

    public User getUploader() { return uploader; }
    public void setUploader(User uploader) { this.uploader = uploader; }
    public String getOriginalFilename() { return originalFilename; }
    public void setOriginalFilename(String originalFilename) { this.originalFilename = originalFilename; }
    public String getStoredFilename() { return storedFilename; }
    public void setStoredFilename(String storedFilename) { this.storedFilename = storedFilename; }
    public String getMimeType() { return mimeType; }
    public void setMimeType(String mimeType) { this.mimeType = mimeType; }
    public long getSizeBytes() { return sizeBytes; }
    public void setSizeBytes(long sizeBytes) { this.sizeBytes = sizeBytes; }
    public String getSha256() { return sha256; }
    public void setSha256(String sha256) { this.sha256 = sha256; }
    public AttachmentKind getKind() { return kind; }
    public void setKind(AttachmentKind kind) { this.kind = kind; }
}
