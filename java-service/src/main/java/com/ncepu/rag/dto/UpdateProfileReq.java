package com.ncepu.rag.dto;

/**
 * 修改本人资料（R-21）。两个字段都可选，规则：
 *
 * <ul>
 *   <li>分开判断：非空/非纯空白才进入更新逻辑，另一个不动；</li>
 *   <li>两个都为空（或都没传）→ 1001「头像或名字不能为空！」；</li>
 *   <li>{@code icon} 存的是 object key（如 {@code avatars/42/9f3a.jpg}），不是 URL。</li>
 * </ul>
 */
public record UpdateProfileReq(String displayName, String icon) {
}
