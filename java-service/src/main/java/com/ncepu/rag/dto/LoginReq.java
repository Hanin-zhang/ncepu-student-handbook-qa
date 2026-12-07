package com.ncepu.rag.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 登录请求（R-01）。 */
public record LoginReq(
        @NotBlank(message = "username 不能为空") @Size(max = 64, message = "username 最长 64 个字符") String username,
        @NotBlank(message = "password 不能为空") @Size(max = 72, message = "password 最长 72 个字符") String password) {
}
