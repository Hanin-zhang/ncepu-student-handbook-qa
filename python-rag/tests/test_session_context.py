"""会话内短期记忆和阈值摘要。历史形状与 Java ChatService 一致。"""

import asyncio
import json

import grpc
import pytest

from app.common.hmac_auth import signed_metadata
from app.grpc_gen_loader import pb2, pb2_grpc
from app.interceptors import HmacInterceptor
from app.rag.banned_words import BannedWord
from app.rag.guard import Guard
from app.rag.session_context import SessionContext, Turn, completed_turns, pending_turns, prepare_context
from app.rag.skill_loader import load_skill
from app.rag.tokenizer import CharRatioCounter
from app.rag_service import RagService
from test_history_grpc import DemoRetriever


def request(*turns, user="u", session="s", question="那什么时候申请？"):
    history = [
        pb2.HistoryTurn(role=role, content=text)
        for turn in turns
        for role, text in [("user", turn.question), ("assistant", turn.answer)]
    ]
    return pb2.ChatRequest(
        user_id=user, session_id=session, history=history, question=question,
        trace_id="session-test", memory_enabled=False,
    )


FIRST = Turn("我是本科生，转专业需要什么条件？", "旧答复[[C99]]")
SECOND = Turn("那材料呢？", "请查阅手册。")
THIRD = Turn("如何提交？", "按学院安排。")
FOURTH = Turn("什么时候申请？", "见通知。")


@pytest.fixture
def guard():
    return Guard(load_skill("campus-policy-qa"))


class Model:
    def __init__(self):
        self.answers = []
        self.summaries = []

    async def stream_chat(self, messages, **opts):
        if "会话摘要" in messages[0]["content"]:
            self.summaries.append(json.loads(messages[-1]["content"]))
            yield "本科生正在了解转专业申请。"
        else:
            self.answers.append(messages)
            yield "请以教务通知为准。[[C1]]"


def test_threshold_counts_both_roles_and_keeps_six_turns(settings_factory, guard):
    recent = [Turn(f"那需要哪些材料{i}？", f"答复{i}") for i in range(6)]
    for threshold, expected in [(FIRST.tokens + 1, False), (FIRST.tokens, True), (1, True)]:
        cfg = settings_factory(context_summary_threshold_tokens=threshold)
        state = prepare_context(request(FIRST, *recent), guard, [], cfg)
        assert bool(pending_turns(state, cfg)) == expected
        assert state.subject == "本科生转专业"
        data = json.loads(state.render(2400, 6))
        assert data["近期问答"] == [turn.data() for turn in recent]
        assert data["较早提问"] == [FIRST.question]
        assert "旧答复" not in str(data)


def test_current_defaults_and_budget(settings_factory, guard):
    settings = settings_factory()
    old = Turn("奖学金", "文" * 2997)
    assert old.tokens == settings.context_summary_threshold_tokens == 2000
    state = prepare_context(request(old, *([SECOND] * 6)), guard, [], settings)
    assert pending_turns(state, settings) == (old,)
    assert settings.context_recent_turns == 6
    assert not state.render(3, 6)
    state = SessionContext(turns=(old, FIRST))
    rendered = state.render(65, 6)
    assert CharRatioCounter().count(rendered) <= 65
    assert json.loads(rendered)["近期问答"] == [FIRST.data()]
    assert "C99" not in rendered


def test_retains_conditions_between_summaries_without_old_answers():
    state = SessionContext(
        summary="咨询奖学金。", turns=(Turn("我是大二学生。", "旧答复"), SECOND, THIRD),
    )
    data = json.loads(state.render(2400, 2))
    assert data["较早会话摘要"] == state.summary
    assert data["较早提问"] == ["我是大二学生。"]
    assert data["近期问答"] == [SECOND.data(), THIRD.data()]
    assert "旧答复" not in str(data)


def test_oversized_latest_answer_does_not_hide_question():
    state = SessionContext(turns=(Turn("转专业材料？[[C1]]", "答" * 4000),))
    text = state.render(40, 6)
    assert json.loads(text) == {"较早提问": ["转专业材料？"]}
    assert CharRatioCounter().count(text) <= 40


def test_malformed_and_changed_guard(settings_factory, guard):
    bad = request(FIRST, SECOND)
    bad.history[1].role = "system"
    assert completed_turns(bad.history) == (SECOND,)
    bad.history[-1].content = "  "
    assert not prepare_context(bad, guard, [], settings_factory()).turns
    req = request(FIRST, SECOND)
    req.session_summary = "转专业"
    state = prepare_context(req, guard, [BannedWord("转专业")], settings_factory())
    assert not state.subject and FIRST not in state.turns and not state.summary


def test_incremental_summary(settings_factory):
    async def run():
        model = Model()
        service = RagService(settings_factory(context_recent_turns=2, context_summary_threshold_tokens=1),
                             llm=model)
        try:
            assert not (await service.SummarizeSession(request(FIRST, SECOND), None)).covered_turns
            result = await service.SummarizeSession(request(FIRST, SECOND, THIRD), None)
            assert result.covered_turns == 1 and result.subject == "本科生转专业"
            req = request(SECOND, THIRD, FOURTH)
            req.session_summary, req.summary_subject = result.text, result.subject
            second = await service.SummarizeSession(req, None)
            assert second.covered_turns == 1 and second.subject == result.subject
            assert model.summaries == [
                {"上次摘要": "", "后续提问": [FIRST.question]},
                {"上次摘要": "本科生正在了解转专业申请。", "后续提问": [SECOND.question]},
            ]
        finally:
            await service.aclose()

    asyncio.run(run())


@pytest.mark.parametrize("problem", ["timeout", "error", "citation", "empty", "oversize", "banned"])
def test_failed_summary_keeps_bounded_excerpt(settings_factory, guard, problem):
    class BrokenModel:
        async def stream_chat(self, messages, **opts):
            if problem == "timeout":
                await asyncio.sleep(1)
            if problem == "error":
                raise RuntimeError("model unavailable")
            yield {"empty": "", "citation": "旧结论[[C7]]", "oversize": "字" * 1000, "banned": "禁词"}[problem]

    async def run():
        service = RagService(settings_factory(
            context_recent_turns=2, context_summary_threshold_tokens=1,
            context_summary_tokens=32, context_summary_timeout_seconds=0.05,
        ), llm=BrokenModel())
        try:
            req = request(FIRST, SECOND, THIRD)
            req.banned_words.add(word="禁词", scope="BOTH", match_type="CONTAINS")
            result = await service.SummarizeSession(req, None)
            assert "转专业" in result.text and result.covered_turns == 1
            assert CharRatioCounter().count(result.text) <= 32
        finally:
            await service.aclose()

    asyncio.run(run())


def test_signed_grpc_reopen_and_topic_change(settings_factory):
    async def run():
        settings = settings_factory(context_recent_turns=2, context_summary_threshold_tokens=FIRST.tokens)
        model = Model()
        retriever = DemoRetriever()
        service = RagService(settings, retriever=retriever, llm=model)
        server = grpc.aio.server(interceptors=[HmacInterceptor(settings)])
        pb2_grpc.add_RagServiceServicer_to_server(service, server)
        port = server.add_insecure_port("127.0.0.1:0")
        await server.start()

        async def ask(req):
            metadata = signed_metadata("rag.RagService/Chat", req, settings.hmac_key_id, settings.hmac_secret)
            async with grpc.aio.insecure_channel(f"127.0.0.1:{port}") as channel:
                frames = [f async for f in pb2_grpc.RagServiceStub(channel).Chat(req, metadata=metadata, timeout=5)]
                assert frames[-1].finished
                return [c.section_path for frame in frames for c in frame.citations]

        try:
            assert await ask(request(FIRST, SECOND, question=THIRD.question)) == ["转专业"]
            first = model.answers[-1][-1]["content"]
            assert FIRST.question in first and SECOND.answer in first and "C99" not in first
            batch = request(FIRST, SECOND, THIRD)
            metadata = signed_metadata("rag.RagService/SummarizeSession", batch, settings.hmac_key_id, settings.hmac_secret)
            async with grpc.aio.insecure_channel(f"127.0.0.1:{port}") as channel:
                stub = pb2_grpc.RagServiceStub(channel)
                result = await stub.SummarizeSession(batch, metadata=metadata, timeout=5)
                reopened = request(SECOND, THIRD)
                reopened.session_summary = result.text
                reopened.summary_subject = result.subject
                signed = signed_metadata("rag.RagService/Chat", reopened, settings.hmac_key_id, settings.hmac_secret)
                reopened.summary_subject = "奖学金"
                with pytest.raises(grpc.aio.AioRpcError) as exc:
                    await stub.Chat(reopened, metadata=signed, timeout=5).read()
                assert exc.value.code() == grpc.StatusCode.UNAUTHENTICATED
                reopened.summary_subject = result.subject
            assert await ask(reopened) == ["转专业"]
            assert len(model.summaries) == 1
            assert retriever.queries[-1] == "本科生转专业什么时候申请？"
            sent = model.answers[-1][-1]["content"]
            assert "本科生正在了解转专业申请。" in sent and "旧答复" not in sent
            assert "用户长期记忆" not in sent
            assert await ask(request(SECOND, THIRD, user="other")) == []
            assert await ask(request(SECOND, THIRD, session="new")) == []
            assert await ask(request(SECOND, THIRD, question="奖学金如何申请？")) == ["奖学金"]
            assert retriever.queries[-1] == "奖学金如何申请？"
            multi = Turn("转专业和奖学金怎么办？", "请说明问题。")
            assert await ask(request(THIRD, multi)) == []
        finally:
            await server.stop(0)
            await service.aclose()

    asyncio.run(run())
