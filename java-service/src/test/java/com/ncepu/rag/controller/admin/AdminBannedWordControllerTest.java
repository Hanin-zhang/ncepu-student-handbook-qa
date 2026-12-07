package com.ncepu.rag.controller.admin;

import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.dto.BannedWordRequest;
import com.ncepu.rag.dto.BannedWordView;
import com.ncepu.rag.dto.PageResult;
import com.ncepu.rag.security.AuthUser;
import com.ncepu.rag.service.BannedWordException;
import com.ncepu.rag.service.BannedWordService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P07 管理端违禁词接口（R-15~R-18）。
 *
 * <p>用 standaloneSetup，不启动 Spring 上下文：这里只验路由、统一响应体与错误码映射。
 * P08 起创建人来自 SecurityContext，因此用例通过 {@link #admin(long)} 注入登录用户
 * 模拟 JWT 过滤器写入的认证信息（不重复验证安全链本身，见 SecurityTest）。
 */
class AdminBannedWordControllerTest {

    private BannedWordService service;
    private MockMvc mockMvc;

    private static final BannedWordView VIEW = new BannedWordView(
            1L, "敏感词", "QUESTION", "CONTAINS", true, 9L, null, null);

    /** 模拟 JwtAuthFilter 写入的登录用户（ROLE_ADMIN）。 */
    private static RequestPostProcessor admin(long userId) {
        return request -> {
            var authentication = new UsernamePasswordAuthenticationToken(
                    new AuthUser(userId, "admin", null, List.of("ADMIN")),
                    null,
                    List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
            SecurityContextHolder.getContext().setAuthentication(authentication);
            return request;
        };
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @BeforeEach
    void setUp() {
        service = mock(BannedWordService.class);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new AdminBannedWordController(service))
                .setControllerAdvice(new AdminBannedWordExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("R-15：列表返回统一响应体")
    void list() throws Exception {
        when(service.list(1, 20, null))
                .thenReturn(new PageResult<>(List.of(VIEW), 1L, 1, 20));

        mockMvc.perform(get("/api/admin/banned-words"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].word").value("敏感词"))
                .andExpect(jsonPath("$.data.items[0].matchType").value("CONTAINS"))
                .andExpect(jsonPath("$.data.items[0].enabled").value(true));
    }

    @Test
    @DisplayName("R-16：新增成功")
    void create() throws Exception {
        when(service.create(any(BannedWordRequest.class), eq(9L))).thenReturn(VIEW);

        mockMvc.perform(post("/api/admin/banned-words")
                        .with(admin(9L))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"word\":\"敏感词\",\"scope\":\"QUESTION\",\"enabled\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.id").value(1))
                .andExpect(jsonPath("$.data.word").value("敏感词"));
    }

    @Test
    @DisplayName("R-17：修改成功")
    void update() throws Exception {
        when(service.update(eq(1L), any(BannedWordRequest.class))).thenReturn(VIEW);

        mockMvc.perform(put("/api/admin/banned-words/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"word\":\"敏感词\",\"scope\":\"QUESTION\",\"enabled\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(1));
    }

    @Test
    @DisplayName("R-18：删除返回 204")
    void deleteWord() throws Exception {
        mockMvc.perform(delete("/api/admin/banned-words/1"))
                .andExpect(status().isNoContent());

        verify(service).delete(1L);
    }

    @Test
    @DisplayName("重复词条 → 409 / 1007")
    void duplicateReturnsConflict() throws Exception {
        when(service.create(any(BannedWordRequest.class), any()))
                .thenThrow(new BannedWordException(
                        ErrorCodes.DUPLICATE_RESOURCE, "违禁词已存在"));

        mockMvc.perform(post("/api/admin/banned-words")
                        .with(admin(9L))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"word\":\"敏感词\",\"scope\":\"QUESTION\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1007));
    }

    @Test
    @DisplayName("不存在 id → 404 / 1004")
    void notFound() throws Exception {
        when(service.update(eq(1L), any(BannedWordRequest.class)))
                .thenThrow(new BannedWordException(ErrorCodes.NOT_FOUND, "不存在"));

        mockMvc.perform(put("/api/admin/banned-words/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"word\":\"敏感词\",\"scope\":\"QUESTION\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1004));
    }

    @Test
    @DisplayName("非法 scope / match_type → 400 / 1001")
    void invalidInput() throws Exception {
        when(service.create(any(BannedWordRequest.class), any()))
                .thenThrow(new BannedWordException(
                        ErrorCodes.PARAM_INVALID, "scope 非法"));

        mockMvc.perform(post("/api/admin/banned-words")
                        .with(admin(9L))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"word\":\"敏感词\",\"scope\":\"OTHER\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1001));
    }

    @Test
    @DisplayName("非法 JSON → 400 / 1001")
    void malformedJson() throws Exception {
        mockMvc.perform(post("/api/admin/banned-words")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{bad json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1001));
    }
}
