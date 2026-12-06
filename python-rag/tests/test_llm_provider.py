"""LLM Provider：SSE 解析、reasoning 忽略、错误映射、模型注册表。"""

from __future__ import annotations

import asyncio
from pathlib import Path

import httpx
import pytest

from app.models.llm_provider import (
    LLMConfigurationError,
    LLMRateLimitedError,
    MockLLMProvider,
    OpenAICompatibleProvider,
    ProviderSpec,
    load_model_registry,
)


def _spec() -> ProviderSpec:
    return ProviderSpec(
        model_id="glm-5.3-flash",
        provider="glm",
        display_name="GLM",
        base_url="https://llm.example.com/v1",
        api_key="secret",
        model="glm-test",
    )


def _collect(provider, messages):
    async def run():
        return [token async for token in provider.stream_chat(messages)]

    return asyncio.run(run())


def test_sse_parses_content_and_ignores_reasoning() -> None:
    body = (
        'data: {"choices":[{"delta":{"reasoning_content":"思考"}}]}\n\n'
        'data: {"choices":[{"delta":{"content":"你"}}]}\n\n'
        'data: {"choices":[{"delta":{"content":"好"}}]}\n\n'
        "data: [DONE]\n\n"
    )

    def handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path.endswith("/chat/completions")
        assert request.headers["authorization"] == "Bearer secret"
        return httpx.Response(200, text=body)

    provider = OpenAICompatibleProvider(
        _spec(), transport=httpx.MockTransport(handler)
    )
    assert _collect(provider, [{"role": "user", "content": "q"}]) == ["你", "好"]


def test_http_429_maps_to_rate_limited() -> None:
    provider = OpenAICompatibleProvider(
        _spec(),
        transport=httpx.MockTransport(lambda request: httpx.Response(429, text="busy")),
    )
    with pytest.raises(LLMRateLimitedError):
        _collect(provider, [{"role": "user", "content": "q"}])


def test_reasoning_only_stream_is_an_error_not_empty_answer() -> None:
    body = (
        'data: {"choices":[{"delta":{"reasoning_content":"思考"}}]}\n\n'
        "data: [DONE]\n\n"
    )
    provider = OpenAICompatibleProvider(
        _spec(),
        transport=httpx.MockTransport(lambda request: httpx.Response(200, text=body)),
    )
    with pytest.raises(Exception) as exc:
        _collect(provider, [{"role": "user", "content": "q"}])
    assert "未返回正文" in str(exc.value)


def test_registry_resolves_default_and_rejects_unknown(settings_factory, tmp_path: Path) -> None:
    config = tmp_path / "models.yaml"
    config.write_text(
        """
default_model: glm-5.3-flash
models:
  - id: glm-5.3-flash
    provider: glm
    display_name: GLM
    config_prefix: llm_glm
    fallback_prefix: llm
  - id: deepseek-chat
    provider: deepseek
    display_name: DS
    config_prefix: llm_deepseek
""",
        encoding="utf-8",
    )
    settings = settings_factory(
        models_config_path=str(config),
        llm_glm_base_url="https://glm.example.com/v1",
        llm_glm_api_key="glm-key",
        llm_glm_model="glm-test",
    )

    registry = load_model_registry(settings)
    spec = registry.resolve(None)
    assert spec.model_id == "glm-5.3-flash"
    assert spec.base_url == "https://glm.example.com/v1"
    assert registry.resolve("glm-5.3-flash").model == "glm-test"
    with pytest.raises(LLMConfigurationError):
        registry.resolve("not-exist")


def test_registry_falls_back_to_default_when_file_missing(settings_factory) -> None:
    settings = settings_factory()
    registry = load_model_registry(settings)
    spec = registry.resolve(None)
    assert spec.model_id == settings.default_llm_model
    assert spec.base_url == settings.llm_base_url
    assert spec.model == settings.llm_model


def test_mock_provider_counts_calls() -> None:
    provider = MockLLMProvider(["a", "b"])
    assert _collect(provider, [{"role": "user", "content": "q"}]) == ["a", "b"]
    assert provider.calls == 1
