package com.chatflow.controller;

import com.chatflow.dto.ApiResponse;
import com.chatflow.dto.AuthDtos.ChangePasswordRequest;
import com.chatflow.dto.PageResponse;
import com.chatflow.dto.UserDtos.MeDto;
import com.chatflow.dto.UserDtos.UpdateProfileRequest;
import com.chatflow.dto.UserDtos.UserDto;
import com.chatflow.entity.Attachment;
import com.chatflow.security.ChatUserPrincipal;
import com.chatflow.service.AttachmentService;
import com.chatflow.service.UserService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@RestController
@RequestMapping("/api/users")
@Validated
public class UserController {

    private final UserService users;
    private final AttachmentService attachments;

    public UserController(UserService users, AttachmentService attachments) {
        this.users = users;
        this.attachments = attachments;
    }

    @GetMapping
    public ApiResponse<PageResponse<UserDto>> list(@AuthenticationPrincipal ChatUserPrincipal me,
                                                   @RequestParam(required = false) String q,
                                                   @RequestParam(defaultValue = "0") @Min(0) int page,
                                                   @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return ApiResponse.ok(users.search(me.getId(), q, page, size));
    }

    @GetMapping("/search")
    public ApiResponse<PageResponse<UserDto>> search(@AuthenticationPrincipal ChatUserPrincipal me,
                                                     @RequestParam String q,
                                                     @RequestParam(defaultValue = "0") @Min(0) int page,
                                                     @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        return ApiResponse.ok(users.search(me.getId(), q, page, size));
    }

    @GetMapping("/online")
    public ApiResponse<List<UserDto>> online(@AuthenticationPrincipal ChatUserPrincipal me) {
        return ApiResponse.ok(users.online(me.getId()));
    }

    @GetMapping("/{id}")
    public ApiResponse<UserDto> get(@PathVariable long id) {
        return ApiResponse.ok(users.get(id));
    }

    @PutMapping("/me")
    public ApiResponse<MeDto> updateProfile(@AuthenticationPrincipal ChatUserPrincipal me,
                                            @Valid @RequestBody UpdateProfileRequest req) {
        return ApiResponse.ok(users.updateProfile(me.getId(), req));
    }

    @PutMapping("/me/password")
    public ApiResponse<Void> changePassword(@AuthenticationPrincipal ChatUserPrincipal me,
                                            @Valid @RequestBody ChangePasswordRequest req) {
        users.changePassword(me.getId(), req.currentPassword(), req.newPassword());
        return ApiResponse.ok();
    }

    @PostMapping(value = "/me/avatar", consumes = "multipart/form-data")
    public ApiResponse<MeDto> uploadAvatar(@AuthenticationPrincipal ChatUserPrincipal me,
                                           @RequestParam("file") MultipartFile file) {
        Attachment a = attachments.upload(me.getId(), file);
        return ApiResponse.ok(users.setAvatar(me.getId(), a));
    }

    @GetMapping("/{id}/avatar")
    public ResponseEntity<Resource> avatar(@PathVariable long id) {
        AttachmentService.Download d = attachments.avatarOf(id);
        return FileResponses.serve(d.attachment(), d.resource(), true);
    }
}
