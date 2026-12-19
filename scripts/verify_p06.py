#!/usr/bin/env python3
"""P06 全链路联调脚本：上传（Java）→ 检索 → 生成 → 引用 → 断言。

一次跑完四件事，每步失败都能定位到具体环节：

  1. 前置检查：CA 证书存在、Python gRPC 端口可连
  2. 上传链路（可选）：POST /api/admin/documents，断言 code=0 / status=SUCCESS / chunkCount>0
  3. 问答链路：gRPC Chat，断言帧序列、正文无 `[[C` 残留、引用条数、trace 回显
  4. 汇总：任一步失败即非零退出

用法：
    # 只验证问答链路（不需要 Java / MySQL，只要 Qdrant 里有数据）
    python-rag/.venv/bin/python scripts/verify_p06.py

    # 连 Java 一起验：上传一份文档，再问同一个问题
    python-rag/.venv/bin/python scripts/verify_p06.py --java-base http://127.0.0.1:8080 --doc 学生手册.md

    # 指定模型 / 关闭上传
    python-rag/.venv/bin/python scripts/verify_p06.py --model-id glm-5.3-flash --skip-upload

退出码：0=全部通过；1=断言失败；2=环境不可用（连不上/证书缺失）。
"""

from __future__ import annotations

import argparse
import json
import socket
import sys
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[1]
PY_ROOT = REPO_ROOT / "python-rag"
sys.path.insert(0, str(PY_ROOT))

import grpc  # noqa: E402

from app.grpc_gen_loader import pb2, pb2_grpc  # noqa: E402
from grpc_auth import auth_metadata  # noqa: E402


def port_open(host: str, port: int, timeout: float = 1.5) -> bool:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.settimeout(timeout)
        return sock.connect_ex((host, port)) == 0


def upload_document(base: str, doc: Path, trace_id: str, timeout: float) -> tuple[bool, dict]:
    """最小 multipart 实现，避免为脚本引入 requests 依赖。"""
    boundary = f"----p06{uuid.uuid4().hex}"
    head = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="file"; filename="{doc.name}"\r\n'
        "Content-Type: text/markdown\r\n\r\n"
    ).encode()
    tail = f"\r\n--{boundary}--\r\n".encode()
    body = head + doc.read_bytes() + tail

    req = urllib.request.Request(
        f"{base.rstrip('/')}/api/admin/documents",
        data=body,
        method="POST",
        headers={
            "Content-Type": f"multipart/form-data; boundary={boundary}",
            "X-Trace-Id": trace_id,
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            payload = json.loads(resp.read().decode("utf-8"))
            return resp.status == 200, payload
    except urllib.error.HTTPError as exc:  # 4xx/5xx 也带回统一响应体，读出来更有用
        try:
            return False, json.loads(exc.read().decode("utf-8"))
        except Exception:  # noqa: BLE001
            return False, {"message": f"HTTP {exc.code}"}
    except Exception as exc:  # noqa: BLE001
        return False, {"message": str(exc)}


def main() -> int:
    ap = argparse.ArgumentParser(description="P06 全链路联调")
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=50051, help="Python gRPC 端口（GRPC_PORT）")
    ap.add_argument("--ca", default=str(REPO_ROOT / "deploy/certs/ca.crt"))
    ap.add_argument("--java-base", default="", help="如 http://127.0.0.1:8080；为空则跳过上传")
    ap.add_argument("--doc", default="学生手册.md", help="待上传文件（相对仓库根）")
    ap.add_argument("--skip-upload", action="store_true")
    ap.add_argument("--question", default="转专业需要什么条件？")
    ap.add_argument("--model-id", default="", help="ChatRequest.model_id；空=服务端默认")
    ap.add_argument("--min-citations", type=int, default=1, help="期望最少引用条数；0 表示允许无引用")
    ap.add_argument("--chat-timeout", type=float, default=180.0)
    ap.add_argument("--upload-timeout", type=float, default=600.0)
    args = ap.parse_args()

    trace_id = f"p06-{int(time.time())}"
    failures: list[str] = []

    # ---------- 1. 前置检查 ----------
    ca = Path(args.ca)
    if not ca.is_file():
        print(f"❌ CA 证书不存在：{ca}（先跑 bash scripts/gen-dev-certs.sh）", file=sys.stderr)
        return 2
    if not port_open(args.host, args.port):
        print(f"❌ 连不上 Python gRPC：{args.host}:{args.port}", file=sys.stderr)
        print("   先启动：cd python-rag && .venv/bin/python -m app", file=sys.stderr)
        return 2
    print(f"✅ 前置检查：CA 就绪，gRPC {args.host}:{args.port} 可连；trace_id={trace_id}")

    # ---------- 2. 上传链路（可选） ----------
    if args.java_base and not args.skip_upload:
        doc = Path(args.doc)
        if not doc.is_absolute():
            doc = REPO_ROOT / doc
        if not doc.is_file():
            print(f"❌ 待上传文件不存在：{doc}", file=sys.stderr)
            return 2
        print(f"→ 上传 {doc.name}（{doc.stat().st_size / 1024:.0f} KB）到 {args.java_base} …")
        ok, payload = upload_document(args.java_base, doc, trace_id, args.upload_timeout)
        data = payload.get("data") or {}
        if not ok or payload.get("code") != 0:
            failures.append(f"上传失败：code={payload.get('code')} message={payload.get('message')}")
            print(f"❌ 上传失败：{payload}")
        else:
            status = data.get("status")
            chunks = data.get("chunkCount") or data.get("chunk_count") or 0
            print(f"   code=0 status={status} chunkCount={chunks} docId={data.get('docId', '')[:8]}…")
            if status != "SUCCESS":
                failures.append(f"上传状态不是 SUCCESS：{status}")
            if chunks <= 0:
                failures.append(f"chunkCount 非正数：{chunks}")
    else:
        print("→ 跳过上传（未给 --java-base 或显式 --skip-upload）")

    # ---------- 3. 问答链路 ----------
    credentials = grpc.ssl_channel_credentials(root_certificates=ca.read_bytes())
    channel = grpc.secure_channel(f"{args.host}:{args.port}", credentials)
    health_request = pb2.HealthRequest(trace_id=trace_id)
    try:
        stub = pb2_grpc.RagServiceStub(channel)

        health = stub.HealthCheck(health_request, timeout=5.0, metadata=auth_metadata("HealthCheck", health_request))
        print(f"→ HealthCheck healthy={health.healthy} version={health.version}")
        if not health.healthy:
            failures.append("HealthCheck 返回 healthy=false")

        req = pb2.ChatRequest(
            user_id="verify-user",
            session_id="verify-session",
            question=args.question,
            trace_id=trace_id,
        )
        if args.model_id:
            req.model_id = args.model_id

        frames = list(stub.Chat(req, timeout=args.chat_timeout, metadata=auth_metadata("Chat", req)))
        if not frames:
            failures.append("Chat 未返回任何帧")
        else:
            contents = [f.content for f in frames if f.event_type == pb2.CHAT_EVENT_CONTENT]
            citations = [c for f in frames if f.event_type == pb2.CHAT_EVENT_CITATION for c in f.citations]
            last = frames[-1]
            text = "".join(contents)

            print(f"   帧数={len(frames)} CONTENT={len(contents)} CITATION={len(citations)} 末帧={pb2.ChatEventType.Name(last.event_type)}")
            for i, c in enumerate(citations[:3], 1):
                print(f"   引用{i}: rank={c.rank} {c.section_path[-40:]} | {c.clause or '（无条款）'}")

            if [f.seq for f in frames] != list(range(1, len(frames) + 1)):
                failures.append("seq 不连续（应为 1..N）")
            if last.event_type != pb2.CHAT_EVENT_FINISHED or not last.finished:
                failures.append("末帧不是 FINISHED(true)")
            if "[[C" in text:
                failures.append(f"正文残留引用标记：{text[-40:]!r}")
            if len(citations) < args.min_citations:
                failures.append(f"引用不足：{len(citations)} < {args.min_citations}")
            if not text.strip():
                failures.append("正文为空")
            if frames[0].trace_id and frames[0].trace_id != trace_id:
                failures.append(f"trace_id 未回显：{frames[0].trace_id!r} != {trace_id!r}")
    except grpc.RpcError as exc:
        failures.append(f"gRPC 调用失败：{getattr(exc, 'code', lambda: '?')()} {exc.details() if hasattr(exc, 'details') else exc}")
    finally:
        channel.close()

    # ---------- 4. 汇总 ----------
    print()
    if failures:
        for item in failures:
            print(f"❌ {item}")
        print(f"\n结果：{len(failures)} 项失败")
        return 1
    print("✅ 全链路通过：上传 → 检索 → 生成 → 引用解析")
    print(f"   反查日志：grep {trace_id}  （Java 与 Python 两侧应出现同一 trace）")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
