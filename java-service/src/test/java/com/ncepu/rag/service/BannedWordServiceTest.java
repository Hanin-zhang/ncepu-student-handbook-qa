package com.ncepu.rag.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.dto.BannedWordRequest;
import com.ncepu.rag.dto.BannedWordView;
import com.ncepu.rag.dto.PageResult;
import com.ncepu.rag.entity.BannedWord;
import com.ncepu.rag.mapper.BannedWordMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P07 违禁词服务用例（不连 MySQL）。
 *
 * <p>覆盖：快照只含启用词条、版本随内容变化、scope/match_type/长度校验、
 * 唯一键冲突（1007）、不存在（1004）、分页参数（1001）。
 */
class BannedWordServiceTest {

    private BannedWordMapper mapper;
    private BannedWordService service;

    @BeforeEach
    void setUp() {
        mapper = mock(BannedWordMapper.class);
        service = new BannedWordService(mapper);
    }

    @Test
    @DisplayName("快照只映射启用词条，match_type 恒为 CONTAINS")
    void enabledSnapshotMapsFields() {
        when(mapper.selectList(any())).thenReturn(List.of(
                row(1L, "敏感词", "QUESTION", 1, "CONTAINS"),
                row(2L, "另一词", "BOTH", 1, "EXACT")));

        BannedWordSnapshot snapshot = service.enabledSnapshot();

        assertThat(snapshot.words()).hasSize(2);
        assertThat(snapshot.words().get(0).getWord()).isEqualTo("敏感词");
        assertThat(snapshot.words().get(0).getScope()).isEqualTo("QUESTION");
        assertThat(snapshot.words().get(0).getMatchType()).isEqualTo("CONTAINS");
        assertThat(snapshot.words().get(1).getMatchType()).isEqualTo("CONTAINS");
        assertThat(snapshot.version()).isNotZero();
    }

    @Test
    @DisplayName("空词表版本为 0")
    void emptySnapshotVersionIsZero() {
        when(mapper.selectList(any())).thenReturn(List.of());

        BannedWordSnapshot snapshot = service.enabledSnapshot();

        assertThat(snapshot.words()).isEmpty();
        assertThat(snapshot.version()).isZero();
    }

    @Test
    @DisplayName("快照每次查库且只取 enabled=1（停用后下一次问答立即生效）")
    @SuppressWarnings("unchecked")
    void enabledSnapshotQueriesEnabledEveryTime() {
        when(mapper.selectList(any())).thenReturn(List.of());

        service.enabledSnapshot();
        service.enabledSnapshot();

        ArgumentCaptor<Wrapper<BannedWord>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(mapper, times(2)).selectList(captor.capture());
        assertThat(captor.getValue().getSqlSegment()).contains("enabled");
    }

    @Test
    @DisplayName("词表内容变化时版本变化，内容相同则版本稳定")
    void versionChangesWithContent() {
        when(mapper.selectList(any())).thenReturn(List.of(
                row(1L, "敏感词", "QUESTION", 1, "CONTAINS")));
        long first = service.enabledSnapshot().version();
        long second = service.enabledSnapshot().version();
        assertThat(second).isEqualTo(first);

        when(mapper.selectList(any())).thenReturn(List.of(
                row(1L, "敏感词", "QUESTION", 1, "CONTAINS"),
                row(2L, "新增词", "BOTH", 1, "CONTAINS")));
        assertThat(service.enabledSnapshot().version()).isNotEqualTo(first);
    }

    @Test
    @DisplayName("新增：trim、scope 大写、match_type 缺省 CONTAINS、enabled 缺省 1")
    void createNormalizesAndDefaults() {
        when(mapper.selectCount(any())).thenReturn(0L);

        BannedWordView view = service.create(
                new BannedWordRequest(" 敏感词 ", "question", null, null), 9L);

        ArgumentCaptor<BannedWord> captor = ArgumentCaptor.forClass(BannedWord.class);
        verify(mapper).insert(captor.capture());
        BannedWord inserted = captor.getValue();
        assertThat(inserted.getWord()).isEqualTo("敏感词");
        assertThat(inserted.getScope()).isEqualTo("QUESTION");
        assertThat(inserted.getMatchType()).isEqualTo("CONTAINS");
        assertThat(inserted.getEnabled()).isEqualTo(1);
        assertThat(inserted.getCreatedBy()).isEqualTo(9L);
        assertThat(view.word()).isEqualTo("敏感词");
    }

    @Test
    @DisplayName("新增：重复 (word, scope) 返回 1007")
    void createRejectsDuplicate() {
        when(mapper.selectCount(any())).thenReturn(1L);

        assertThatThrownBy(() -> service.create(
                new BannedWordRequest("敏感词", "BOTH", true, "CONTAINS"), 1L))
                .isInstanceOf(BannedWordException.class)
                .satisfies(exc -> assertThat(((BannedWordException) exc).getCode())
                        .isEqualTo(ErrorCodes.DUPLICATE_RESOURCE));
    }

    @Test
    @DisplayName("新增：并发写入触发唯一键异常也映射 1007")
    void createMapsDuplicateKeyException() {
        when(mapper.selectCount(any())).thenReturn(0L);
        doThrow(new DuplicateKeyException("dup"))
                .when(mapper).insert(any(BannedWord.class));

        assertThatThrownBy(() -> service.create(
                new BannedWordRequest("敏感词", "BOTH", true, "CONTAINS"), 1L))
                .isInstanceOf(BannedWordException.class)
                .satisfies(exc -> assertThat(((BannedWordException) exc).getCode())
                        .isEqualTo(ErrorCodes.DUPLICATE_RESOURCE));
    }

    @Test
    @DisplayName("校验：空词、超长、非法 scope、非法 match_type 都是 1001")
    void createRejectsInvalidInput() {
        assertCode(() -> service.create(
                new BannedWordRequest("", "BOTH", true, "CONTAINS"), 1L),
                ErrorCodes.PARAM_INVALID);
        assertCode(() -> service.create(
                new BannedWordRequest("x".repeat(129), "BOTH", true, "CONTAINS"), 1L),
                ErrorCodes.PARAM_INVALID);
        assertCode(() -> service.create(
                new BannedWordRequest("词", "OTHER", true, "CONTAINS"), 1L),
                ErrorCodes.PARAM_INVALID);
        assertCode(() -> service.create(
                new BannedWordRequest("词", "BOTH", true, "EXACT"), 1L),
                ErrorCodes.PARAM_INVALID);
    }

    @Test
    @DisplayName("修改不存在的 id 返回 1004")
    void updateNotFound() {
        when(mapper.selectById(any())).thenReturn(null);

        assertCode(() -> service.update(1L,
                new BannedWordRequest("词", "BOTH", true, "CONTAINS")),
                ErrorCodes.NOT_FOUND);
    }

    @Test
    @DisplayName("删除不存在的 id 返回 1004")
    void deleteNotFound() {
        when(mapper.deleteById(anyLong())).thenReturn(0);

        assertCode(() -> service.delete(1L), ErrorCodes.NOT_FOUND);
    }

    @Test
    @DisplayName("分页参数非法返回 1001")
    void listRejectsInvalidPaging() {
        assertCode(() -> service.list(0, 20, null), ErrorCodes.PARAM_INVALID);
        assertCode(() -> service.list(1, 0, null), ErrorCodes.PARAM_INVALID);
        assertCode(() -> service.list(1, 101, null), ErrorCodes.PARAM_INVALID);
    }

    @Test
    @DisplayName("列表按 enabled 过滤并返回分页信息")
    void listReturnsPage() {
        when(mapper.selectCount(any())).thenReturn(1L);
        when(mapper.selectList(any())).thenReturn(List.of(
                row(1L, "敏感词", "QUESTION", 1, "CONTAINS")));

        PageResult<BannedWordView> page = service.list(1, 20, true);

        assertThat(page.items()).hasSize(1);
        assertThat(page.total()).isEqualTo(1L);
        assertThat(page.page()).isEqualTo(1);
        assertThat(page.size()).isEqualTo(20);
        assertThat(page.items().get(0).enabled()).isTrue();
    }

    private void assertCode(Runnable action, int code) {
        assertThatThrownBy(action::run)
                .isInstanceOf(BannedWordException.class)
                .satisfies(exc -> assertThat(((BannedWordException) exc).getCode())
                        .isEqualTo(code));
    }

    private BannedWord row(long id, String word, String scope, int enabled, String matchType) {
        BannedWord row = new BannedWord();
        row.setId(id);
        row.setWord(word);
        row.setScope(scope);
        row.setEnabled(enabled);
        row.setMatchType(matchType);
        return row;
    }
}
