package com.ncepu.rag.dto;

/**
 * 邮箱 + 验证码登录（不存在则自动注册为 STUDENT）。
 *
 * <p>{@code username} / {@code password} 是**注册时的可选项**：两者都可为空，
 * 为空即"用户跳过"，此时用户名为邮箱、无密码（后续只能验证码登录）。
 * 邮箱已存在时这两个字段被忽略——验证码登录不允许顺带改别人的账号资料。
 */
public record EmailLoginReq(String email, String code, String username, String password) {
}
