# Python RAG 服务镜像
# 构建上下文 = 仓库根（需要 config/models.yaml 与 proto/）
FROM python:3.11-slim AS base
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 TZ=Asia/Shanghai
WORKDIR /app

RUN apt-get update && apt-get install -y --no-install-recommends \
      ca-certificates curl tzdata \
    && rm -rf /var/lib/apt/lists/*

COPY python-rag/requirements.txt /tmp/requirements.txt
RUN pip install --no-cache-dir -r /tmp/requirements.txt

COPY python-rag/app /app/app
COPY config /app/config

# 非 root
RUN useradd -r -u 10002 -m raguser && chown -R raguser:raguser /app
USER raguser

EXPOSE 50051
# TLS 证书由 compose 挂载到 /app/certs，路径通过 RAG_TLS_CERT/KEY/CA 指定
CMD ["python","-m","app"]
