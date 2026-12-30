"""环境变量配置脚手架（03 §9.2 的 Python 侧全量清单）。

设计要点：

* **必填项不设默认值**（``Field(...)``）。缺了就抛错并报出**环境变量名**，
  不做「静默用默认值」的容错——TLS / HMAC 这类安全配置静默降级就是事故。
* 本模块**只做校验与建模**，不发起任何外部连接；连接能力在 P02 之后逐步接入。
* Secret 字段提供 :meth:`Settings.masked_summary`，日志里只出现 ``***``。
"""

from __future__ import annotations

import os
from pathlib import Path

from pydantic import Field, ValidationError, model_validator
from pydantic_settings import BaseSettings, SettingsConfigDict

_REPO_ROOT = Path(__file__).resolve().parents[2]  # python-rag/app/config.py → 仓库根

# 本机开发读仓库根的 .env；测试与 CI 用 RAG_DISABLE_DOTENV=1 关掉，
# 否则"缺某个变量必须启动失败"这类用例会被 .env 里的值悄悄补上。
_ENV_FILES: tuple = () if os.environ.get("RAG_DISABLE_DOTENV") else (_REPO_ROOT / ".env", ".env")

# 字段名 → 环境变量名。用于把 pydantic 的 missing 错误翻译成用户看得懂的变量名。
FIELD_TO_ENV: dict[str, str] = {
    "grpc_tls_cert_path": "GRPC_TLS_CERT_PATH",
    "grpc_tls_key_path": "GRPC_TLS_KEY_PATH",
    "hmac_key_id": "HMAC_KEY_ID",
    "hmac_secret": "HMAC_SECRET",
    "qdrant_url": "QDRANT_URL",
    "embedding_base_url": "EMBEDDING_BASE_URL",
    "embedding_api_key": "EMBEDDING_API_KEY",
    "embedding_model": "EMBEDDING_MODEL",
    "llm_base_url": "LLM_BASE_URL",
    "llm_api_key": "LLM_API_KEY",
    "llm_model": "LLM_MODEL",
}

_SECRET_FIELDS = frozenset(
    {"hmac_secret", "qdrant_api_key", "embedding_api_key", "rerank_api_key", "llm_api_key", "memory_gateway_token"}
)

# 需要在启动时确认「文件真实存在且可读」的字段（P02 起 TLS 真正用到它们）。
_PHASE1_FILE_FIELDS: dict[str, str] = {
    "grpc_tls_cert_path": "GRPC_TLS_CERT_PATH",
    "grpc_tls_key_path": "GRPC_TLS_KEY_PATH",
}


class ConfigError(RuntimeError):
    """配置校验失败。消息里必须包含**环境变量名**，供启动日志与运维排查直接定位。"""

    def __init__(self, problems: list[str]) -> None:
        self.problems = problems
        super().__init__("；".join(problems))


class Settings(BaseSettings):
    """与 03 §9.2 一一对应的运行时配置。"""

    # 读取仓库根的 .env（本机开发用）；CI/容器里通常直接注入环境变量。
    # 优先级：真实环境变量 > .env，所以 CI 不会被本地文件干扰。
    # 没有 .env 时 pydantic-settings 会静默忽略，不影响启动。
    model_config = SettingsConfigDict(
        env_file=_ENV_FILES,
        env_file_encoding="utf-8",
        extra="ignore",
    )

    # ---- gRPC 服务端 ----
    grpc_port: int = 50051
    grpc_tls_cert_path: str = Field(...)  # 必填；不配则拒绝启动（禁止明文，NFR-03）
    grpc_tls_key_path: str = Field(...)   # 必填 · Secret

    # ---- 服务间 HMAC ----
    hmac_key_id: str = Field(..., pattern=r"^[A-Za-z0-9._-]{1,64}$")
    hmac_secret: str = Field(..., pattern=r"\S", repr=False)
    hmac_clock_skew_seconds: int = Field(default=60, ge=1, le=600)
    nonce_cache_max: int = Field(default=120000, ge=1)

    # ---- Qdrant ----
    qdrant_url: str = Field(...)          # 必填
    qdrant_api_key: str = ""              # Secret，Qdrant 开启鉴权时必填
    qdrant_collection: str = "campus_policy_chunks"
    memory_collection: str = Field("user_memories", min_length=1)
    memory_gateway_token: str = Field("", repr=False)
    memory_top_k: int = Field(4, ge=1, le=10)
    memory_prompt_tokens: int = Field(300, ge=1, le=1000)
    memory_timeout_seconds: float = Field(3.0, gt=0, le=30)

    # 会话内上下文独立于长期记忆开关。均按 CharRatioCounter 估算。
    context_recent_turns: int = Field(6, ge=1, le=32)
    context_summary_threshold_tokens: int = Field(2000, ge=1, le=32000)
    context_summary_tokens: int = Field(400, ge=32, le=2000)
    context_prompt_tokens: int = Field(2400, ge=1, le=32000)
    context_summary_timeout_seconds: float = Field(20, gt=0, le=120)

    # ---- 文档存储 ----
    doc_storage_dir: str = "./storage/documents"

    # ---- Embedding（云端默认，UD-05）----
    embedding_provider: str = "cloud"     # local（本地 BGE）为备选分支，一期不实现
    embedding_base_url: str = Field(...)  # 必填 · 待确认 Q-02
    embedding_api_key: str = Field(...)   # 必填 · Secret
    embedding_model: str = Field(...)     # 必填 · 决定向量维度，禁止硬编码维数
    # P04 定稿：阿里云 Qwen `qwen3.7-text-embedding`，1024 维。
    # 维度必须可配置：03 §7.1 要求 collection 的 size 由 provider.dim 运行时提供，
    # 换模型只改配置 + 重建 collection，不在代码里找数字。
    embedding_dimension: int = 1024
    # DashScope 的 workspace 不是密钥，但随账号走；留空时由 DashScope SDK 读同名环境变量。
    embedding_workspace_id: str = ""
    embedding_batch_size: int = 20      # DashScope 单次批量上限；写大也会被工厂截断到 20

    # ---- LLM（默认 GLM-5.3-Flash；会话可按 model_id 选择，见 config/models.yaml）----
    llm_provider: str = "cloud"
    llm_base_url: str = Field(...)        # 必填
    llm_api_key: str = Field(...)         # 必填 · Secret
    llm_model: str = Field(...)           # 必填
    llm_timeout_connect: int = 10
    llm_timeout_first_token: int = 30
    llm_timeout_total: int = 120
    llm_max_tokens: int = 4096            # 单轮答案上限；GLM-5.3 的 reasoning 也占额度
    llm_temperature: float = 0.2

    # P06：会话级模型切换。默认模型是**内部 model_id**，不是上游模型名；
    # 上游 model 名由下面各 provider 的 *_model 字段（或通用 LLM_MODEL）提供。
    default_llm_model: str = "glm-5.3-flash"
    models_config_path: str = "config/models.yaml"

    # 可选 provider 配置（留空表示未启用；只有被 model_id 选中且配置完整才可用）。
    # GLM 缺省回退到通用 LLM_*，因此当前 .env 不需要新增变量即可跑通。
    llm_glm_base_url: str = ""
    llm_glm_api_key: str = ""
    llm_glm_model: str = ""
    llm_deepseek_base_url: str = ""
    llm_deepseek_api_key: str = ""
    llm_deepseek_model: str = ""
    llm_qwen_base_url: str = ""
    llm_qwen_api_key: str = ""
    llm_qwen_model: str = ""

    # ---- 检索与分块（均为建议值，待确认）----
    bm25_enabled: bool = True
    bm25_top_k: int = Field(10, ge=1, le=100)
    hybrid_vector_top_k: int = Field(10, ge=1, le=100)
    bm25_timeout_ms: int = Field(500, ge=1, le=30000)
    bm25_k1: float = Field(1.5, gt=0, allow_inf_nan=False)
    bm25_b: float = Field(0.75, ge=0, le=1)
    bm25_dict_path: str = ""
    rrf_k: int = Field(1, ge=1, le=10000)
    rrf_article_weight: float = Field(1.0, gt=0, le=10)
    rrf_keyword_weight: float = Field(0.4, gt=0, le=10)
    # P21：仅对实际融合后的候选批量重排，默认沿用 P20。
    rerank_enabled: bool = False
    rerank_provider: str = "qwen"
    rerank_workspace_id: str = ""
    rerank_base_url: str = ""
    rerank_api_key: str = Field("", repr=False)
    rerank_model: str = "qwen3.7-text-rerank"
    rerank_candidate_k: int = Field(10, ge=1, le=200)
    rerank_timeout_ms: int = Field(1500, ge=1, le=30000)
    rerank_max_concurrency: int = Field(4, ge=1, le=128)
    retrieval_top_k: int = 5
    retrieval_min_score: float = 0.0
    retrieval_max_top_k: int = 10         # 客户端 top_k 的硬上限，防 prompt 被撑爆
    prompt_budget_tokens: int = 8000      # 粗略 token 预算，超出按分数从低到高丢块
    citation_snippet_length: int = 200    # 引用摘要最大字符数（句末优先截断）
    chunk_target_tokens: int = 400
    chunk_max_tokens: int = 600
    chunk_overlap_tokens: int = 80
    chunk_min_tokens: int = 60

    # ---- Skill / 日志 ----
    # P07 起移除 ENABLE_SKILL：Skill 配置恒定加载，避免「关掉提示词顺带关掉
    # 边界词与拒答文案」的半开状态。SKILL.md 缺失时启动即失败（fail-fast）。
    skill_name: str = "campus-policy-qa"
    log_level: str = "INFO"

    @model_validator(mode="after")
    def _check_cert_files(self) -> "Settings":
        """证书/私钥必须**真的存在且可读**，光有非空字符串不算通过。

        这是 P01 遗留的洞：路径非空 ≠ 文件可用。如果只校验非空，TLS 初始化会推迟到
        P02 建 Server 时才抛错，而那时的报错通常长得像"握手失败/网络不通"，
        排查成本极高。这里在启动阶段就把话说清楚，并带上环境变量名。
        """
        problems: list[str] = []
        if not self.memory_collection.strip() or self.memory_collection.strip() == self.qdrant_collection.strip():
            problems.append("MEMORY_COLLECTION 必须与 QDRANT_COLLECTION 不同，且不能为空")
        if self.memory_gateway_token and (
            len(self.memory_gateway_token) < 32
            or not self.memory_gateway_token.isascii()
            or any(not 33 <= ord(char) <= 126 for char in self.memory_gateway_token)
        ):
            problems.append("MEMORY_GATEWAY_TOKEN 必须是至少 32 位的可见 ASCII 字符")
        for field_name, env_name in _PHASE1_FILE_FIELDS.items():
            raw = getattr(self, field_name)
            if not raw:
                continue  # 空值由 Field(...) 的 missing 校验负责，不在这里重复报
            path = Path(raw)
            if not path.is_file():
                problems.append(f"{env_name} 指向的文件不存在: {path}")
            elif not os.access(path, os.R_OK):
                problems.append(f"{env_name} 指向的文件不可读: {path}")
        if self.embedding_dimension <= 0:
            problems.append("EMBEDDING_DIMENSION 必须大于 0")
        if self.embedding_batch_size <= 0:
            problems.append("EMBEDDING_BATCH_SIZE 必须大于 0")
        if self.retrieval_max_top_k <= 0:
            problems.append("RETRIEVAL_MAX_TOP_K 必须大于 0")
        if self.prompt_budget_tokens <= 0:
            problems.append("PROMPT_BUDGET_TOKENS 必须大于 0")
        if self.citation_snippet_length <= 0:
            problems.append("CITATION_SNIPPET_LENGTH 必须大于 0")
        if self.llm_max_tokens <= 0:
            problems.append("LLM_MAX_TOKENS 必须大于 0")
        if problems:
            raise ValueError("；".join(problems))
        return self

    def masked_summary(self) -> str:
        """返回一行脱敏摘要，供启动日志使用（不含任何 Secret 值）。"""
        pairs = [
            f"grpc_port={self.grpc_port}",
            f"hmac_key_id={self.hmac_key_id}",
            f"qdrant_url={self.qdrant_url}",
            f"qdrant_collection={self.qdrant_collection}",
            f"embedding_provider={self.embedding_provider}",
            f"embedding_model={self.embedding_model}",
            f"embedding_dimension={self.embedding_dimension}",
            f"llm_provider={self.llm_provider}",
            f"llm_model={self.llm_model}",
            f"default_llm_model={self.default_llm_model}",
            f"bm25_enabled={self.bm25_enabled}",
            f"rerank_enabled={self.rerank_enabled}",
            f"rerank_model={self.rerank_model}",
            f"retrieval_top_k={self.retrieval_top_k}",
            f"retrieval_max_top_k={self.retrieval_max_top_k}",
            f"chunk_max_tokens={self.chunk_max_tokens}",
            f"skill_name={self.skill_name}",
        ]
        return ", ".join(pairs)


def load_settings() -> Settings:
    """读取并校验环境变量；任何校验失败都抛 :class:`ConfigError`，消息含变量名。

    错误分两类，都要报出来，不能只报一类：
    * ``missing`` —— 必填项没配（翻译成环境变量名）；
    * 其余（如文件不存在）—— pydantic 的 value_error，消息里已经带变量名。
    """
    try:
        return Settings()
    except ValidationError as exc:
        missing: list[str] = []
        others: list[str] = []
        for err in exc.errors():
            if err.get("type") == "missing":
                field = str(err["loc"][0])
                missing.append(FIELD_TO_ENV.get(field, field.upper()))
            else:
                message = str(err.get("msg", "")).replace("Value error, ", "")
                if err["loc"] and err["loc"][0] in {
                    "hmac_key_id", "hmac_secret", "hmac_clock_skew_seconds", "nonce_cache_max"
                }:
                    message = f"{err['loc'][0].upper()} 配置无效"
                if message:
                    others.append(message)

        problems: list[str] = []
        if missing:
            problems.append("缺少必填环境变量: " + ", ".join(sorted(set(missing))))
        problems.extend(others)
        if problems:
            raise ConfigError(problems) from exc
        raise
