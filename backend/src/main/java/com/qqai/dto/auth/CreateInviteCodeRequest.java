package com.qqai.dto.auth;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;

/** 管理员创建邀请码请求。expiresAt 为空表示永不过期（仍受 active/maxUses 限制）。 */
public record CreateInviteCodeRequest(
        @Min(1) @Max(1000) Integer maxUses,
        LocalDateTime expiresAt,
        @Size(max = 200) String note
) {
}
