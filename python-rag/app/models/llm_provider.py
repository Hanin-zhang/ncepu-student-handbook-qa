"""LLM Provider 抽象与模型注册表（P06）。

设计目标（03 §4.2.8 / NFR-15）：

* ``generator`` 只依赖 ``LLMProvider`` 接口，不出现任何厂商名；
* 会话通过 ``ChatRequest.model_id`` 选择一个**内部 model_id**，由
  :class:`ModelRegistry` 解析成 :class:`ProviderSpec`；
* GLM / DeepSeek / 千问都走 OpenAI 兼容的 ``/chat/completions`` + SSE，
  因此一个 :class:`OpenAICompatibleProvider` 就够；若某家协议不同，
  在注册表里换成专属实现即可，不动 generator；
* 只转发 ``delta.content``。``reasoning_content`` / thinking 字段不能当正文，
  否则前端会把思考过程当答案展示。

Secret 只从 :class:`Settings` 读取，日志中不出现 api_key 与完整 prompt。
"""

from __future__ import annotations

import asyncio
import json
import logging
from abc import ABC, abstractmethod
from collections.abc import AsyncIterator, Mapping, Sequence
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

import httpx

from app.config import Settings

logger = logging.getLogger("rag_service.llm")

_REPO_ROOT = Path(__file__).resolve().parents[3]  # app/models/llm_provider.py → 仓库根


# ---------------------------------------------------------------------------
# 错误类型：pipeline 只按 code / retryable 映射为 ChatChunk.error 或 gRPC status
# ---------------------------------------------------------------------------
class LLMError(RuntimeError):
    code = "LLM_UNAVAILABLE"
    retryable = True


class LLMRateLimitedError(LLMError):
    code = "LLM_RATE_LIMITED"


class LLMTimeoutError(LLMError):
    code = "LLM_TIMEOUT"


class LLMInvalidRequestError(LLMError):
    code = "LLM_INVALID_REQUEST"
    retryable = False


class LLMUnavailableError(LLMError):
    code = "LLM_UNAVAILABLE"


class LLMConfigurationError(LLMError):
    code = "LLM_NOT_CONFIGURED"
    retryable = False


# ---------------------------------------------------------------------------
# 注册表
# ---------------------------------------------------------------------------
@dataclass(frozen=True)
class ProviderSpec:
    """一次模型选择的完整运行参数（不含 Secret 日志）。"""

    model_id: str
    provider: str
    display_name: str
    base_url: str
    api_key: str
    model: str
    extra_body: Mapping[str, Any] = field(default_factory=dict)
    timeout_connect: float = 10.0
    timeout_first_token: float = 30.0
    timeout_total: float = 120.0
    max_tokens: int = 1024
    temperature: float = 0.2

    def public_dict(self) -> dict[str, Any]:
        """供 /api/chat/models 一类的展示接口使用；**不返回 key / base_url**。"""
        return {
            "id": self.model_id,
            "displayName": self.display_name,
            "provider": self.provider,
        }


@dataclass(frozen=True)
class ModelRegistry:
    default_model_id: str
    specs: Mapping[str, ProviderSpec]

    def resolve(self, model_id: str | None) -> ProviderSpec:
        key = (model_id or "").strip() or self.default_model_id
        spec = self.specs.get(key)
        if spec is None:
            raise LLMConfigurationError(
                f"未知或未启用的 model_id: {key}（可用: {sorted(self.specs)}）"
            )
        return spec

    def available_models(self) -> list[dict[str, Any]]:
        return [spec.public_dict() for spec in self.specs.values()]


def _read_yaml(path: Path) -> dict[str, Any]:
    import yaml

    data = yaml.safe_load(path.read_text(encoding="utf-8"))
    if not isinstance(data, dict):
        raise LLMConfigurationError(f"模型注册表格式错误（顶层必须是对象）: {path}")
    return data


def _setting(settings: Settings, prefix: str, suffix: str) -> str:
    value = getattr(settings, f"{prefix}_{suffix}", "") if prefix else ""
    return str(value or "").strip()


def _resolve_provider_fields(
    settings: Settings,
    prefix: str,
    fallback_prefix: str | None,
) -> tuple[str, str, str]:
    """按 ``<prefix>_base_url/api_key/model`` 取配置；缺省回退到 fallback 前缀。"""
    base_url = _setting(settings, prefix, "base_url")
    api_key = _setting(settings, prefix, "api_key")
    model = _setting(settings, prefix, "model")
    if fallback_prefix:
        base_url = base_url or _setting(settings, fallback_prefix, "base_url")
        api_key = api_key or _setting(settings, fallback_prefix, "api_key")
        model = model or _setting(settings, fallback_prefix, "model")
    return base_url, api_key, model


def load_model_registry(settings: Settings) -> ModelRegistry:
    """从 ``config/models.yaml`` 构建注册表；文件缺失时退化为默认单模型。

    退化分支的意义：P06 的单元测试与 ``--check-config`` 不需要仓库根一定存在
    共享 YAML；生产环境仍应提供该文件以支持多模型选择。
    """
    path = Path(settings.models_config_path)
    if not path.is_absolute():
        path = _REPO_ROOT / path

    if not path.is_file():
        logger.warning("未找到模型注册表 %s，退化为单模型 %s", path, settings.default_llm_model)
        spec = ProviderSpec(
            model_id=settings.default_llm_model,
            provider=settings.llm_provider,
            display_name=settings.default_llm_model,
            base_url=settings.llm_base_url,
            api_key=settings.llm_api_key,
            model=settings.llm_model,
            timeout_connect=settings.llm_timeout_connect,
            timeout_first_token=settings.llm_timeout_first_token,
            timeout_total=settings.llm_timeout_total,
            max_tokens=settings.llm_max_tokens,
            temperature=settings.llm_temperature,
        )
        return ModelRegistry(default_model_id=spec.model_id, specs={spec.model_id: spec})

    data = _read_yaml(path)
    default_model = str(data.get("default_model") or settings.default_llm_model).strip()
    entries = data.get("models")
    if not isinstance(entries, list) or not entries:
        raise LLMConfigurationError(f"模型注册表没有 models 列表: {path}")

    specs: dict[str, ProviderSpec] = {}
    for entry in entries:
        if not isinstance(entry, dict):
            continue
        model_id = str(entry.get("id") or "").strip()
        if not model_id:
            continue
        prefix = str(entry.get("config_prefix") or "").strip()
        fallback = str(entry.get("fallback_prefix") or "").strip() or None
        base_url, api_key, model = _resolve_provider_fields(settings, prefix, fallback)
        if not (base_url and api_key and model):
            logger.warning("模型 %s 未配置完整（base_url/api_key/model），暂不可用", model_id)
            continue
        specs[model_id] = ProviderSpec(
            model_id=model_id,
            provider=str(entry.get("provider") or "openai-compatible"),
            display_name=str(entry.get("display_name") or model_id),
            base_url=base_url,
            api_key=api_key,
            model=model,
            extra_body=dict(entry.get("extra_body") or {}),
            timeout_connect=float(entry.get("timeout_connect", settings.llm_timeout_connect)),
            timeout_first_token=float(
                entry.get("timeout_first_token", settings.llm_timeout_first_token)
            ),
            timeout_total=float(entry.get("timeout_total", settings.llm_timeout_total)),
            max_tokens=int(entry.get("max_tokens", settings.llm_max_tokens)),
            temperature=float(entry.get("temperature", settings.llm_temperature)),
        )

    if not specs:
        raise LLMConfigurationError("模型注册表中没有任何配置完整的模型")

    if default_model not in specs:
        available = sorted(specs)
        logger.warning("默认模型 %s 不可用，退化为 %s", default_model, available[0])
        default_model = available[0]

    return ModelRegistry(default_model_id=default_model, specs=specs)


# ---------------------------------------------------------------------------
# Provider
# ---------------------------------------------------------------------------
class LLMProvider(ABC):
    """生成侧唯一依赖的接口。"""

    spec: ProviderSpec

    @abstractmethod
    async def stream_chat(
        self, messages: Sequence[Mapping[str, str]], **opts: Any
    ) -> AsyncIterator[str]:
        """流式产出 token 增量；实现方负责超时与错误映射。"""
        raise NotImplementedError

    @abstractmethod
    async def ping(self) -> bool:
        """供 HealthCheck deep 模式使用；不应打印 prompt / key。"""
        raise NotImplementedError


def _map_status(status_code: int, body: str) -> LLMError:
    snippet = body[:200].replace("\n", " ")
    if status_code == 429:
        return LLMRateLimitedError(f"LLM 限流: HTTP 429 {snippet}")
    if status_code in (400, 401, 403, 404, 422):
        return LLMInvalidRequestError(f"LLM 请求无效: HTTP {status_code} {snippet}")
    if status_code >= 500:
        return LLMUnavailableError(f"LLM 上游不可用: HTTP {status_code} {snippet}")
    return LLMUnavailableError(f"LLM 调用失败: HTTP {status_code} {snippet}")


class OpenAICompatibleProvider(LLMProvider):
    """OpenAI 兼容的流式实现（GLM / DeepSeek / 千问均可用）。"""

    def __init__(
        self,
        spec: ProviderSpec,
        *,
        transport: httpx.AsyncBaseTransport | None = None,
    ) -> None:
        self.spec = spec
        self._transport = transport

    @property
    def _url(self) -> str:
        return self.spec.base_url.rstrip("/") + "/chat/completions"

    def _headers(self) -> dict[str, str]:
        return {
            "Authorization": f"Bearer {self.spec.api_key}",
            "Content-Type": "application/json",
            "Accept": "text/event-stream",
        }

    def _payload(self, messages: Sequence[Mapping[str, str]], **opts: Any) -> dict[str, Any]:
        payload: dict[str, Any] = {
            "model": self.spec.model,
            "messages": list(messages),
            "stream": True,
            "temperature": opts.get("temperature", self.spec.temperature),
            "max_tokens": opts.get("max_tokens", self.spec.max_tokens),
        }
        payload.update(dict(self.spec.extra_body))
        return payload

    async def stream_chat(
        self, messages: Sequence[Mapping[str, str]], **opts: Any
    ) -> AsyncIterator[str]:
        timeout = httpx.Timeout(
            self.spec.timeout_total,
            connect=self.spec.timeout_connect,
        )
        loop = asyncio.get_running_loop()
        first_content_deadline = loop.time() + self.spec.timeout_first_token
        seen_content = False

        try:
            async with asyncio.timeout(self.spec.timeout_total):
                async with httpx.AsyncClient(
                    timeout=timeout, transport=self._transport
                ) as client:
                    async with client.stream(
                        "POST", self._url, json=self._payload(messages, **opts), headers=self._headers()
                    ) as response:
                        if response.status_code >= 400:
                            body = (await response.aread()).decode("utf-8", "replace")
                            raise _map_status(response.status_code, body)

                        async for line in response.aiter_lines():
                            if not line or line.startswith(":"):
                                continue
                            if not line.startswith("data:"):
                                continue
                            data = line[5:].strip()
                            if data == "[DONE]":
                                break
                            try:
                                event = json.loads(data)
                            except json.JSONDecodeError:
                                logger.warning("忽略无法解析的 SSE 行: %s", data[:120])
                                continue
                            choices = event.get("choices") or []
                            if not choices:
                                continue
                            delta = choices[0].get("delta") or {}
                            content = delta.get("content")
                            if not content:
                                # reasoning_content / role 等字段一律不作为正文
                                if not seen_content and loop.time() > first_content_deadline:
                                    raise LLMTimeoutError("等待首个正文 token 超时")
                                continue
                            if not seen_content:
                                seen_content = True
                            yield str(content)

                if not seen_content:
                    # 典型场景：reasoning 模型把 max_tokens 全用在 reasoning_content 上。
                    # 这种情况不能当成“答案为空”静默返回，否则前端会看到空答案。
                    raise LLMUnavailableError(
                        "模型流结束但未返回正文（reasoning 可能占满了 max_tokens）"
                    )
        except TimeoutError as exc:
            raise LLMTimeoutError("LLM 总耗时超时") from exc
        except httpx.TimeoutException as exc:
            raise LLMTimeoutError("LLM 连接/读取超时") from exc
        except httpx.RequestError as exc:
            raise LLMUnavailableError(f"LLM 网络错误: {type(exc).__name__}") from exc

    async def ping(self) -> bool:
        """最小化探测：一次 1-token 非流式请求。会产生少量费用，只在 deep 健康检查用。"""
        timeout = httpx.Timeout(
            self.spec.timeout_connect,
            connect=self.spec.timeout_connect,
            read=self.spec.timeout_first_token,
        )
        payload = {
            "model": self.spec.model,
            "messages": [{"role": "user", "content": "ping"}],
            "stream": False,
            "max_tokens": 1,
        }
        payload.update(dict(self.spec.extra_body))
        try:
            async with httpx.AsyncClient(timeout=timeout, transport=self._transport) as client:
                response = await client.post(self._url, json=payload, headers=self._headers())
                return response.status_code < 400
        except (httpx.HTTPError, TimeoutError):
            return False


class MockLLMProvider(LLMProvider):
    """测试用：按给定片段流式返回，并记录调用次数与 messages。"""

    def __init__(
        self,
        chunks: Sequence[str],
        *,
        model_id: str = "mock-model",
        delay: float = 0.0,
    ) -> None:
        self.spec = ProviderSpec(
            model_id=model_id,
            provider="mock",
            display_name="Mock",
            base_url="http://mock.invalid",
            api_key="mock",
            model=model_id,
        )
        self._chunks = list(chunks)
        self._delay = delay
        self.calls = 0
        self.messages_seen: list[list[dict[str, str]]] = []

    async def stream_chat(
        self, messages: Sequence[Mapping[str, str]], **opts: Any
    ) -> AsyncIterator[str]:
        self.calls += 1
        self.messages_seen.append([dict(m) for m in messages])
        for chunk in self._chunks:
            if self._delay:
                await asyncio.sleep(self._delay)
            if chunk:
                yield chunk

    async def ping(self) -> bool:
        return True


def create_llm_provider(spec: ProviderSpec) -> LLMProvider:
    """工厂：当前所有厂商都走 OpenAI 兼容实现；协议不同时在此分派。"""
    return OpenAICompatibleProvider(spec)
