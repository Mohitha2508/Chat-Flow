package com.chatflow.service;

import com.chatflow.dto.MessageDtos.AttachmentDto;
import com.chatflow.dto.MessageDtos.MessageDto;
import com.chatflow.dto.MessageDtos.ReplyPreview;
import com.chatflow.dto.UserDtos.MeDto;
import com.chatflow.dto.UserDtos.UserDto;
import com.chatflow.entity.Attachment;
import com.chatflow.entity.AttachmentKind;
import com.chatflow.entity.Message;
import com.chatflow.entity.User;
import com.chatflow.util.TextUtils;
import com.chatflow.websocket.PresenceManager;
import org.springframework.stereotype.Component;

/** Entity to DTO conversion in one place, so tombstones and URLs are consistent everywhere. */
@Component
public class DtoMapper {

    private final PresenceManager presence;

    public DtoMapper(PresenceManager presence) {
        this.presence = presence;
    }

    public static String avatarUrl(User u) {
        return u.getAvatarAttachmentId() == null ? null
                : "/api/users/" + u.getId() + "/avatar?v=" + u.getAvatarAttachmentId();
    }

    public UserDto user(User u) {
        return new UserDto(u.getId(), u.getUsername(), u.getDisplayName(), u.getBio(), avatarUrl(u),
                presence.isOnline(u.getId()), u.getLastSeenAt(), u.getCreatedAt());
    }

    public MeDto me(User u) {
        return new MeDto(u.getId(), u.getUsername(), u.getEmail(), u.getDisplayName(), u.getBio(), avatarUrl(u),
                u.getRole().name(), presence.isOnline(u.getId()), u.getLastSeenAt(), u.getCreatedAt());
    }

    public static AttachmentDto attachment(Attachment a) {
        if (a == null) return null;
        String download = "/api/attachments/" + a.getId() + "/download";
        String preview = a.getKind() == AttachmentKind.IMAGE ? download + "?inline=true" : null;
        return new AttachmentDto(a.getId(), a.getOriginalFilename(), a.getMimeType(), a.getSizeBytes(),
                a.getKind().name(), download, preview, a.getCreatedAt());
    }

    public static MessageDto message(Message m) {
        User s = m.getSender();
        boolean deleted = m.isDeleted();
        ReplyPreview reply = null;
        Message r = m.getReplyTo();
        if (r != null) {
            reply = new ReplyPreview(r.getId(), r.getSender().getId(), r.getSender().getDisplayName(),
                    r.isDeleted() ? null : TextUtils.snippet(r.getContent() != null ? r.getContent()
                            : (r.getAttachment() != null ? "📎 Attachment" : ""), 120),
                    r.isDeleted());
        }
        return new MessageDto(m.getId(),
                m.getConversation() != null ? m.getConversation().getId() : null,
                m.getRoom() != null ? m.getRoom().getId() : null,
                s.getId(), s.getUsername(), s.getDisplayName(), avatarUrl(s),
                deleted ? null : m.getContent(),
                m.getCreatedAt(), m.getStatus().name(),
                m.getEditCount() > 0, m.getEditedAt(), deleted,
                deleted ? null : reply,
                deleted ? null : attachment(m.getAttachment()),
                m.getClientMessageId());
    }
}
