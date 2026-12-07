package com.ncepu.rag.dto;

/** 邮箱 + 验证码登录（不存在则自动注册为 STUDENT）。 */
public record EmailLoginReq(String email, String code) {
}
