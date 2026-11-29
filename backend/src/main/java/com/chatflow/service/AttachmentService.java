package com.chatflow.service;

import com.chatflow.config.ChatFlowProperties;
import com.chatflow.dto.MessageDtos.AttachmentDto;
import com.chatflow.entity.Attachment;
import com.chatflow.entity.Message;
import com.chatflow.entity.User;
import com.chatflow.exception.ApiException;
import com.chatflow.repository.AttachmentRepository;
import com.chatflow.repository.MessageRepository;
import com.chatflow.repository.UserRepository;
import com.chatflow.util.FileTypeDetector;
import com.chatflow.util.TextUtils;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

/**
 * Attachment upload/download. Files travel over HTTP multipart, never over the WebSocket; the socket only
 * carries the resulting attachment id. Validation: size limit, content-based type detection against an
 * allow-list, sanitised display names, random storage names.
 */
@Service
public class AttachmentService {

    private static final int HEAD_BYTES = 8192;

    private final AttachmentRepository attachments;
    private final MessageRepository messages;
    private final UserRepository users;
    private final StorageService storage;
    private final MessageService messageService;
    private final long maxBytes;

    public AttachmentService(AttachmentRepository attachments, MessageRepository messages, UserRepository users,
                             StorageService storage, MessageService messageService, ChatFlowProperties props) {
        this.attachments = attachments;
        this.messages = messages;
        this.users = users;
        this.storage = storage;
        this.messageService = messageService;
        this.maxBytes = props.storage().maxFileSizeBytes();
    }

    public record Download(Attachment attachment, Resource resource) { }

    @Transactional
    public Attachment upload(long userId, MultipartFile file) {
        if (file == null || file.isEmpty()) throw ApiException.badRequest("No file was uploaded");
        if (file.getSize() > maxBytes) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE", "File exceeds the 10 MB limit");
        }
        String displayName = TextUtils.safeFilename(file.getOriginalFilename());
        String ext = TextUtils.extensionOf(displayName);
        try {
            byte[] head;
            try (InputStream in = file.getInputStream()) {
                head = in.readNBytes(HEAD_BYTES);
            }
            FileTypeDetector.Detected type = FileTypeDetector.detect(head, ext, file::getInputStream);
            if (type == null) {
                throw new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_FILE_TYPE",
                        "Allowed: PNG, JPEG, GIF, WebP, PDF, DOC/DOCX, XLS/XLSX, PPT/PPTX, TXT, CSV, MD, ZIP");
            }
            StorageService.StoredFile stored = storage.store(file.getInputStream(), type.extension(), maxBytes);
            User uploader = users.getReferenceById(userId);
            Attachment a = new Attachment();
            a.setUploader(uploader);
            a.setOriginalFilename(displayName);
            a.setStoredFilename(stored.storedName());
            a.setMimeType(type.mimeType());
            a.setSizeBytes(stored.size());
            a.setSha256(stored.sha256());
            a.setKind(type.kind());
            return attachments.save(a);
        } catch (IOException e) {
            throw new UncheckedIOException("Upload failed", e);
        }
    }

    public AttachmentDto toDto(Attachment a) {
        return DtoMapper.attachment(a);
    }

    /**
     * Authorization: the uploader, a platform admin, anyone who can access a message carrying the file,
     * or (for profile pictures) any signed-in user.
     */
    @Transactional(readOnly = true)
    public Download download(long attachmentId, long me, boolean admin) {
        Attachment a = attachments.findWithUploader(attachmentId).orElseThrow(() -> ApiException.notFound("Attachment"));
        boolean allowed = admin || a.getUploader().getId().equals(me) || isAvatar(a);
        if (!allowed) {
            for (Message m : messages.findByAttachmentId(attachmentId)) {
                if (!m.isDeleted() && messageService.canAccess(m, me)) {
                    allowed = true;
                    break;
                }
            }
        }
        if (!allowed) throw ApiException.notFound("Attachment");
        return new Download(a, storage.load(a.getStoredFilename()));
    }

    @Transactional(readOnly = true)
    public Download avatarOf(long userId) {
        User u = users.findById(userId).orElseThrow(() -> ApiException.notFound("User"));
        if (u.getAvatarAttachmentId() == null) throw ApiException.notFound("Avatar");
        Attachment a = attachments.findById(u.getAvatarAttachmentId()).orElseThrow(() -> ApiException.notFound("Avatar"));
        return new Download(a, storage.load(a.getStoredFilename()));
    }

    private boolean isAvatar(Attachment a) {
        User uploader = a.getUploader();
        return a.getId().equals(uploader.getAvatarAttachmentId());
    }
}
