package com.ncepu.rag.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.dto.BannedWordRequest;
import com.ncepu.rag.dto.BannedWordView;
import com.ncepu.rag.dto.PageResult;
import com.ncepu.rag.entity.BannedWord;
import com.ncepu.rag.mapper.BannedWordMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 违禁词维护与快照（P07，FR-31 / FR-33）。
 *
 * 单机按需加载快照。管理端写入成功后失效，下次问答重新加载。
 * <p><b>只支持 CONTAINS</b>：一期不做 EXACT/正则。写入时校验，读取旧数据时
 * 非 CONTAINS 一律按 CONTAINS 处理并 WARN，避免历史数据让匹配语义悄悄变化。
 *
 * <p><b>分页不引入插件</b>：MyBatis-Plus 3.5.9 的 {@code selectPage} 需要额外的
 * 分页依赖；这里用 {@code COUNT + LIMIT/OFFSET} 手工完成，页面参数先校验为
 * 整数再拼 SQL，不存在注入风险。
 */
@Service
public class BannedWordService {

    private static final Logger log = LoggerFactory.getLogger(BannedWordService.class);

    private static final int MAX_WORD_LEN = 128;
    private static final int MAX_PAGE_SIZE = 100;
    private static final String MATCH_CONTAINS = "CONTAINS";
    private static final Set<String> SCOPES = Set.of("QUESTION", "ANSWER", "BOTH");

    private final BannedWordMapper mapper;

    public BannedWordService(BannedWordMapper mapper) {
        this.mapper = mapper;
    }

    private volatile BannedWordSnapshot snapshot;

    /**
     * 启用中的词表快照（P09 的 {@code ChatService.prepare()} 消费）。
     *
     * <p>只返回 {@code enabled=1}；{@code version} 是启用词条内容的哈希，
     * 只用于日志与 HMAC digest，<b>不是缓存键</b>。
     */
    public BannedWordSnapshot enabledSnapshot() {
        var current = snapshot;
        if (current != null) return current;
        synchronized (this) {
            if (snapshot == null) snapshot = loadSnapshot();
            return snapshot;
        }
    }

    private synchronized void invalidate() { snapshot = null; }

    private BannedWordSnapshot loadSnapshot() {
        List<BannedWord> rows = mapper.selectList(
                Wrappers.<BannedWord>lambdaQuery()
                        .eq(BannedWord::getEnabled, 1)
                        .orderByAsc(BannedWord::getId));

        List<com.ncepu.rag.grpc.BannedWord> words = (rows == null ? List.<BannedWord>of() : rows)
                .stream()
                .map(this::toProto)
                .toList();
        return new BannedWordSnapshot(words, versionOf(rows));
    }

    /** R-15：分页列表，可按启用状态过滤。 */
    public PageResult<BannedWordView> list(int page, int size, Boolean enabled) {
        validatePage(page, size);

        var wrapper = Wrappers.<BannedWord>lambdaQuery();
        if (enabled != null) {
            wrapper.eq(BannedWord::getEnabled, enabled ? 1 : 0);
        }

        Long total = mapper.selectCount(wrapper);
        long offset = (long) (page - 1) * size;
        List<BannedWord> rows;
        if (offset >= Integer.MAX_VALUE) {
            rows = List.of();
        } else {
            rows = mapper.selectList(wrapper
                    .orderByAsc(BannedWord::getId)
                    .last("LIMIT " + size + " OFFSET " + offset));
        }

        List<BannedWordView> items = (rows == null ? List.<BannedWord>of() : rows)
                .stream()
                .map(this::toView)
                .toList();
        return new PageResult<>(items, total == null ? 0L : total, page, size);
    }

    /** R-16：新增词条。 */
    public BannedWordView create(BannedWordRequest request, Long operatorId) {
        Normalized normalized = normalize(request, 1);
        if (exists(normalized.word(), normalized.scope())) {
            throw conflict(normalized.word(), normalized.scope());
        }

        BannedWord row = new BannedWord();
        row.setWord(normalized.word());
        row.setScope(normalized.scope());
        row.setMatchType(normalized.matchType());
        row.setEnabled(normalized.enabled());
        row.setCreatedBy(operatorId);

        try {
            mapper.insert(row);
        } catch (DuplicateKeyException exc) {
            // 预检查与插入之间被并发写入：由数据库唯一键兜底。
            throw conflict(normalized.word(), normalized.scope());
        }

        invalidate();
        BannedWord saved = row.getId() == null ? null : mapper.selectById(row.getId());
        return toView(saved == null ? row : saved);
    }

    /** R-17：修改词条（PUT 语义，word/scope/enabled 以请求为准）。 */
    public BannedWordView update(long id, BannedWordRequest request) {
        BannedWord existing = mapper.selectById(id);
        if (existing == null) {
            throw notFound(id);
        }

        int defaultEnabled = existing.getEnabled() == null ? 0 : existing.getEnabled();
        Normalized normalized = normalize(request, defaultEnabled);

        boolean keyChanged = !normalized.word().equals(existing.getWord())
                || !normalized.scope().equals(existing.getScope());
        if (keyChanged && existsOther(normalized.word(), normalized.scope(), id)) {
            throw conflict(normalized.word(), normalized.scope());
        }

        existing.setWord(normalized.word());
        existing.setScope(normalized.scope());
        existing.setMatchType(normalized.matchType());
        existing.setEnabled(normalized.enabled());

        try {
            mapper.updateById(existing);
        } catch (DuplicateKeyException exc) {
            throw conflict(normalized.word(), normalized.scope());
        }

        invalidate();
        BannedWord saved = mapper.selectById(id);
        return toView(saved == null ? existing : saved);
    }

    /** R-18：删除词条。 */
    public void delete(long id) {
        int affected = mapper.deleteById(id);
        if (affected == 0) {
            throw notFound(id);
        }
        invalidate();
    }

    // ------------------------------------------------------------------ 内部

    private boolean exists(String word, String scope) {
        return existsOther(word, scope, null);
    }

    /**
     * 判断 {@code (word, scope)} 是否被**其他**词条占用。
     *
     * <p>更新时必须排除自身：DB 排序规则大小写不敏感，只改大小写时
     * {@code (word, scope)} 看起来“重复”，其实是同一行，不能报 1007。
     */
    private boolean existsOther(String word, String scope, Long excludeId) {
        var wrapper = Wrappers.<BannedWord>lambdaQuery()
                .eq(BannedWord::getWord, word)
                .eq(BannedWord::getScope, scope);
        if (excludeId != null) {
            wrapper.ne(BannedWord::getId, excludeId);
        }
        Long count = mapper.selectCount(wrapper);
        return count != null && count > 0;
    }

    private Normalized normalize(BannedWordRequest request, int defaultEnabled) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }

        String word = request.word() == null ? "" : request.word().trim();
        if (word.isEmpty() || word.length() > MAX_WORD_LEN) {
            throw invalid("word 长度必须为 1~128");
        }

        String scope = request.scope() == null
                ? ""
                : request.scope().trim().toUpperCase(Locale.ROOT);
        if (!SCOPES.contains(scope)) {
            throw invalid("scope 必须是 QUESTION / ANSWER / BOTH");
        }

        String matchType = request.matchType() == null
                ? ""
                : request.matchType().trim().toUpperCase(Locale.ROOT);
        if (matchType.isEmpty()) {
            matchType = MATCH_CONTAINS;
        }
        if (!MATCH_CONTAINS.equals(matchType)) {
            throw invalid("match_type 一期只支持 CONTAINS");
        }

        int enabled = request.enabled() == null
                ? defaultEnabled
                : (request.enabled() ? 1 : 0);
        return new Normalized(word, scope, matchType, enabled);
    }

    private void validatePage(int page, int size) {
        if (page < 1) {
            throw invalid("page 必须 >= 1");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw invalid("size 必须为 1~" + MAX_PAGE_SIZE);
        }
    }

    private com.ncepu.rag.grpc.BannedWord toProto(BannedWord row) {
        return com.ncepu.rag.grpc.BannedWord.newBuilder()
                .setWord(nullToEmpty(row.getWord()))
                .setScope(nullToEmpty(row.getScope()))
                .setMatchType(matchTypeForRead(row.getMatchType(), row.getId()))
                .build();
    }

    private String matchTypeForRead(String raw, Long id) {
        if (raw != null && MATCH_CONTAINS.equalsIgnoreCase(raw.trim())) {
            return MATCH_CONTAINS;
        }
        if (raw != null && !raw.isBlank()) {
            log.warn("banned_word id={} 的 match_type={} 一期不支持，按 CONTAINS 处理", id, raw);
        }
        return MATCH_CONTAINS;
    }

    private BannedWordView toView(BannedWord row) {
        return new BannedWordView(
                row.getId(),
                nullToEmpty(row.getWord()),
                nullToEmpty(row.getScope()),
                MATCH_CONTAINS,
                row.getEnabled() != null && row.getEnabled() == 1,
                row.getCreatedBy(),
                row.getCreatedAt(),
                row.getUpdatedAt());
    }

    /**
     * 启用词条内容哈希：排序后拼接，取 SHA-256 前 8 字节（清掉符号位）。
     *
     * <p>不用 {@code MAX(updated_at)}：删除一条非最新词条时它可能不变，
     * 而版本号会因此“看起来没变”。内容哈希与词表是否变化严格对应。
     */
    private long versionOf(List<BannedWord> rows) {
        if (rows == null || rows.isEmpty()) {
            return 0L;
        }
        List<String> parts = rows.stream()
                .map(row -> nullToEmpty(row.getWord())
                        + "\u0000" + nullToEmpty(row.getScope())
                        + "\u0000" + MATCH_CONTAINS)
                .sorted()
                .toList();

        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                digest.update(part.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
            }
            byte[] bytes = digest.digest();
            long value = 0L;
            for (int i = 0; i < 8; i++) {
                value = (value << 8) | (bytes[i] & 0xFFL);
            }
            return value & Long.MAX_VALUE;
        } catch (NoSuchAlgorithmException exc) {
            throw new IllegalStateException("SHA-256 不可用", exc);
        }
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private BannedWordException invalid(String message) {
        return new BannedWordException(ErrorCodes.PARAM_INVALID, message);
    }

    private BannedWordException notFound(long id) {
        return new BannedWordException(ErrorCodes.NOT_FOUND, "违禁词不存在：id=" + id);
    }

    private BannedWordException conflict(String word, String scope) {
        return new BannedWordException(
                ErrorCodes.DUPLICATE_RESOURCE,
                "违禁词已存在：word=" + word + ", scope=" + scope);
    }

    private record Normalized(String word, String scope, String matchType, int enabled) {
    }
}
