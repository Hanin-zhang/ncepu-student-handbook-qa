# Python RAG 服务镜像
# 构建上下文 = 仓库根（需要 config/models.yaml 与 proto/）
# 注意：proto 桩代码被 .gitignore 排除、不入库，必须在镜像内现场生成。
FROM python:3.11-slim AS base
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 TZ=Asia/Shanghai
WORKDIR /app

RUN apt-get update && apt-get install -y --no-install-recommends \
      ca-certificates curl tzdata \
    && rm -rf /var/lib/apt/lists/*

COPY python-rag/requirements.txt /tmp/requirements.txt
RUN pip install --no-cache-dir -r /tmp/requirements.txt

# proto 桩代码（rag_service_pb2*.py）不在 git 里，必须在构建时由 proto/ 现场生成。
# 目录结构、参数与 python-rag/Makefile 的 proto 目标保持一致；用同一个
# requirements.txt 里的 grpcio-tools 生成，protoc 版本天然与本地一致（25.1）。
COPY proto /tmp/proto
RUN mkdir -p /app/app/grpc_gen \
    && python -m grpc_tools.protoc -I/tmp/proto \
         --python_out=/app/app/grpc_gen \
         --grpc_python_out=/app/app/grpc_gen \
         /tmp/proto/rag_service.proto \
    && rm -rf /tmp/proto

# 先生成桩，再合并应用代码。源码变动不重新运行 protoc。
RUN useradd -r -u 10002 -m raguser && chown -R raguser:raguser /app
COPY --chown=raguser:raguser python-rag/app /app/app
COPY --chown=raguser:raguser config /app/config
USER raguser

EXPOSE 50051
# TLS 证书由 compose 挂载到 /app/certs，路径通过 RAG_TLS_CERT/KEY/CA 指定
CMD ["python","-m","app"]
