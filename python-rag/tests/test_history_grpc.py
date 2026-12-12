import asyncio

import grpc

from app.grpc_gen_loader import pb2, pb2_grpc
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
        current = messages[-1]["content"]
        if messages[0]["content"].startswith("为学生手册检索"):
            yield "转专业什么时候申请？" if current == "那什么时候申请？" else current
        else:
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
            print(f"{session_id}: {question} -> {retriever.queries[-1]} | {citations}")
            return citations

        try:
            first_question = "转专业需要什么条件？"
            assert await ask("original", first_question) == ["转专业"]
            history = [
                pb2.HistoryTurn(role="user", content=first_question),
                pb2.HistoryTurn(role="assistant", content="请以教务通知为准。"),
            ]
            assert await ask("original", "那什么时候申请？", history) == ["转专业"]
            assert await ask("new", "那什么时候申请？") == []
            assert await ask("original", "奖学金什么时候申请？", history) == ["奖学金"]
            assert retriever.queries == [
                first_question, "转专业什么时候申请？", "那什么时候申请？", "奖学金什么时候申请？"
            ]
        finally:
            await server.stop(0)

    asyncio.run(run())
