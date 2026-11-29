package com.chatflow.service;

import com.chatflow.dto.AuthDtos.RegisterRequest;
import com.chatflow.dto.PageResponse;
import com.chatflow.dto.UserDtos.MeDto;
import com.chatflow.dto.UserDtos.UpdateProfileRequest;
import com.chatflow.dto.UserDtos.UserDto;
import com.chatflow.entity.Attachment;
import com.chatflow.entity.AttachmentKind;
import com.chatflow.entity.User;
import com.chatflow.exception.ApiException;
import com.chatflow.repository.UserRepository;
import com.chatflow.util.TextUtils;
import com.chatflow.websocket.PresenceManager;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;

@Service
public class UserService {

    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final DtoMapper mapper;
    private final PresenceManager presence;

    public UserService(UserRepository users, PasswordEncoder encoder, DtoMapper mapper, PresenceManager presence) {
        this.users = users;
        this.encoder = encoder;
        this.mapper = mapper;
        this.presence = presence;
    }

    @Transactional
    public User register(RegisterRequest req) {
        if (!req.password().equals(req.confirmPassword())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PASSWORD_MISMATCH", "Passwords do not match");
        }
        String username = req.username().strip();
        String email = req.email().strip().toLowerCase(Locale.ROOT);
        if (users.existsByUsernameIgnoreCase(username)) {
            throw new ApiException(HttpStatus.CONFLICT, "USERNAME_TAKEN", "That username is already taken");
        }
        if (users.existsByEmailIgnoreCase(email)) {
            throw new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN", "An account with that e-mail already exists");
        }
        User u = new User();
        u.setUsername(username);
        u.setEmail(email);
        u.setPasswordHash(encoder.encode(req.password()));
        String display = TextUtils.trimToNull(req.displayName());
        u.setDisplayName(display != null ? display : username);
        try {
            return users.saveAndFlush(u);
        } catch (DataIntegrityViolationException e) {
            // Lost a race with a concurrent registration of the same name/e-mail.
            throw new ApiException(HttpStatus.CONFLICT, "ACCOUNT_EXISTS", "That username or e-mail is already registered");
        }
    }

    @Transactional(readOnly = true)
    public User require(long id) {
        return users.findById(id).orElseThrow(() -> ApiException.notFound("User"));
    }

    @Transactional(readOnly = true)
    public MeDto me(long id) {
        return mapper.me(require(id));
    }

    @Transactional(readOnly = true)
    public UserDto get(long id) {
        User u = require(id);
        if (!u.isEnabled()) throw ApiException.notFound("User");
        return mapper.user(u);
    }

    @Transactional(readOnly = true)
    public PageResponse<UserDto> search(long me, String q, int page, int size) {
        String term = TextUtils.trimToNull(q);
        String prefix = term == null ? "%" : TextUtils.prefixPattern(term);
        String contains = term == null ? "%" : TextUtils.containsPattern(term);
        return PageResponse.of(users.search(prefix, contains, me, PageRequest.of(page, size)), mapper::user);
    }

    @Transactional(readOnly = true)
    public List<UserDto> online(long me) {
        List<Long> ids = presence.onlineUserIds().stream().filter(id -> id != me).limit(200).toList();
        return users.findByIdIn(ids).stream().filter(User::isEnabled).map(mapper::user).toList();
    }

    @Transactional
    public MeDto updateProfile(long id, UpdateProfileRequest req) {
        User u = require(id);
        u.setDisplayName(req.displayName().strip());
        u.setBio(TextUtils.trimToNull(req.bio()));
        return mapper.me(u);
    }

    @Transactional
    public void changePassword(long id, String current, String next) {
        User u = require(id);
        if (!encoder.matches(current, u.getPasswordHash())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "WRONG_PASSWORD", "Current password is incorrect");
        }
        u.setPasswordHash(encoder.encode(next));
    }

    @Transactional
    public MeDto setAvatar(long id, Attachment attachment) {
        if (attachment.getKind() != AttachmentKind.IMAGE) {
            throw ApiException.badRequest("Profile pictures must be PNG, JPEG, GIF or WebP images");
        }
        User u = require(id);
        u.setAvatarAttachmentId(attachment.getId());
        return mapper.me(u);
    }
}
