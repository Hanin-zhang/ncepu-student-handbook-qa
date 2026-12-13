import asyncio

import grpc

from app.grpc_gen_loader import pb2, pb2_grpc
from app.rag.context import resolve_question, timing_evidence
from app.rag.retriever import RetrievedChunk
from app.rag_service import RagService


class DemoRetriever:
    def __init__(self):
        self.queries = []

    async def retrieve(self, question, **options):
        self.queries.append(question)
        topic = next((name for name in ("转专业", "奖学金") if name in question), None)
        if topic is None:
            return []
        return [RetrievedChunk(
            doc_id="fixture", title="测试手册", section_path=topic, clause="测试条款",
            source="测试夹具", version="demo", chunk_index=0, text=f"{topic}以教务通知为准。",
            score=0.99,
        )]


class DemoModel:
    async def stream_chat(self, messages, **options):
        yield "请以教务通知为准。[[C1]]"


def test_history_aware_retrieval_over_grpc(settings_factory):
    async def run():
        retriever = DemoRetriever()
        server = grpc.aio.server()
        pb2_grpc.add_RagServiceServicer_to_server(
            RagService(settings_factory(), retriever=retriever, llm=DemoModel()), server
        )
        port = server.add_insecure_port("127.0.0.1:0")
        await server.start()

        async def ask(session_id, question, history=()):
            # Fresh client for every request, as when reopening a chat.
            async with grpc.aio.insecure_channel(f"127.0.0.1:{port}") as channel:
                request = pb2.ChatRequest(session_id=session_id, question=question, history=history)
                frames = [frame async for frame in pb2_grpc.RagServiceStub(channel).Chat(request, timeout=8)]
            assert frames[-1].event_type == pb2.CHAT_EVENT_FINISHED
            citations = [item.section_path for frame in frames for item in frame.citations]
            return citations

        try:
            first_question = "转专业需要什么条件？"
            assert await ask("original", first_question) == ["转专业"]
            history = [
                pb2.HistoryTurn(role="user", content=first_question),
                pb2.HistoryTurn(role="assistant", content="部分情形需要医疗证明。"),
            ]
            assert await ask("original", "那什么时候申请？", history) == ["转专业"]
            assert await ask("new", "那什么时候申请？") == []
            assert await ask("original", "奖学金什么时候申请？", history) == ["奖学金"]
            assert retriever.queries == [
                first_question, "转专业什么时候申请？", "奖学金什么时候申请？"
            ]
        finally:
            await server.stop(0)

    asyncio.run(run())


def test_ambiguous_and_explicit_topics():
    history = [
        pb2.HistoryTurn(role="user", content="本科生转专业和奖学金有哪些要求？"),
        pb2.HistoryTurn(role="assistant", content="请看手册。"),
    ]
    assert resolve_question("那什么时候申请？", history).clarify
    explicit = resolve_question("那奖学金什么时候申请？", history)
    assert explicit.question == "那奖学金什么时候申请？"


def test_timing_follow_up_cites_actual_article_not_the_chunk_label(settings_factory):
    from app.rag.pipeline import run_chat
    from app.rag.skill_loader import load_skill

    class TimingRetriever:
        async def retrieve(self, question, **options):
            assert question == "本科生转专业什么时候申请？"
            return [RetrievedChunk(
                doc_id="manual", title="学籍管理规定", section_path="转专业与转学",
                clause="第二十五条", source="学生手册", version="2020", chunk_index=5,
                text="**第二十五条** 特殊招生另有规定。\n\n**第二十六条** 转专业的手续一般在第三学期开学后前四周内办理完毕。",
                score=0.85,
            )]

    async def run():
        settings = settings_factory()
        request = pb2.ChatRequest(question="那什么时候申请？", history=[
            pb2.HistoryTurn(role="user", content="本科生转专业需要满足哪些条件？"),
            pb2.HistoryTurn(role="assistant", content="某些情形需要医疗证明。"),
        ])
        frames = [frame async for frame in run_chat(
            request, None, settings=settings, skill=load_skill(settings.skill_name),
            retriever=TimingRetriever(), llm=None, trace_id="test",
        )]
        assert "第三学期开学后前四周" in frames[0].content
        assert [citation.clause for citation in frames[1].citations] == ["第二十六条"]
        assert frames[-1].finished

    asyncio.run(run())
