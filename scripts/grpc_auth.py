"""直连 Python 的联调脚本使用与服务相同的环境变量优先级。"""
import os
from pathlib import Path

from dotenv import dotenv_values

from app.common.hmac_auth import signed_metadata


def auth_metadata(method, request):
    config = dotenv_values(Path(__file__).resolve().parents[1] / ".env")
    key_id = os.environ.get("HMAC_KEY_ID", config.get("HMAC_KEY_ID"))
    secret = os.environ.get("HMAC_SECRET", config.get("HMAC_SECRET"))
    if not key_id or not secret:
        raise SystemExit("请配置 HMAC_KEY_ID 和 HMAC_SECRET")
    return signed_metadata(f"rag.RagService/{method}", request, key_id, secret)
