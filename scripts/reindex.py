"""请求本机 Python 服务后台重建内存索引，无需重新生成向量。"""
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "python-rag"))
from app.config import Settings


if __name__ == "__main__":
    settings = Settings()
    if not settings.bm25_enabled:
        raise SystemExit("BM25_ENABLED=false，请先启用并重启 Python 服务")
    root = Path(settings.doc_storage_dir).resolve()
    root.mkdir(parents=True, exist_ok=True)
    (root / ".bm25-reindex").touch()
    print(f"已写入重建请求 {root}。请在同一存储目录的服务日志核对“BM25 已切换”。")
