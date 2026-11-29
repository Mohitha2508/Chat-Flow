package com.chatflow.controller;

import com.chatflow.dto.AdminDtos.AdminUserDto;
import com.chatflow.dto.AdminDtos.DashboardDto;
import com.chatflow.dto.AdminDtos.ReportDto;
import com.chatflow.dto.AdminDtos.ResolveReportRequest;
import com.chatflow.dto.AdminDtos.StatisticsDto;
import com.chatflow.dto.AdminDtos.UpdateUserRoleRequest;
import com.chatflow.dto.AdminDtos.UpdateUserStatusRequest;
import com.chatflow.dto.ApiResponse;
import com.chatflow.dto.PageResponse;
import com.chatflow.entity.ReportStatus;
import com.chatflow.security.ChatUserPrincipal;
import com.chatflow.service.AdminService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/** Platform administration. Every route requires ROLE_ADMIN (enforced in SecurityConfig). */
@RestController
@RequestMapping("/api/admin")
@Validated
public class AdminController {

    private final AdminService admin;

    public AdminController(AdminService admin) {
        this.admin = admin;
    }

    @GetMapping("/dashboard")
    public ApiResponse<DashboardDto> dashboard() {
        return ApiResponse.ok(admin.dashboard());
    }

    @GetMapping("/users")
    public ApiResponse<PageResponse<AdminUserDto>> users(@RequestParam(required = false) String q,
                                                         @RequestParam(defaultValue = "0") @Min(0) int page,
                                                         @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return ApiResponse.ok(admin.users(q, page, size));
    }

    @PutMapping("/users/{id}/status")
    public ApiResponse<Void> status(@AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id,
                                    @Valid @RequestBody UpdateUserStatusRequest req) {
        admin.setEnabled(me.getId(), id, req.enabled());
        return ApiResponse.ok();
    }

    @PutMapping("/users/{id}/role")
    public ApiResponse<Void> role(@AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id,
                                  @Valid @RequestBody UpdateUserRoleRequest req) {
        admin.setRole(me.getId(), id, req.role());
        return ApiResponse.ok();
    }

    @GetMapping("/statistics")
    public ApiResponse<StatisticsDto> statistics() {
        return ApiResponse.ok(admin.statistics());
    }

    @GetMapping("/connections")
    public ApiResponse<List<Map<String, Object>>> connections() {
        return ApiResponse.ok(admin.connections());
    }

    @GetMapping("/reports")
    public ApiResponse<PageResponse<ReportDto>> reports(@RequestParam(required = false) ReportStatus status,
                                                        @RequestParam(defaultValue = "0") @Min(0) int page,
                                                        @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return ApiResponse.ok(admin.reports(status, page, size));
    }

    @PostMapping("/reports/{id}/resolve")
    public ApiResponse<ReportDto> resolve(@AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id,
                                          @Valid @RequestBody ResolveReportRequest req) {
        return ApiResponse.ok(admin.resolve(id, me.getId(), req.action()));
    }
}
