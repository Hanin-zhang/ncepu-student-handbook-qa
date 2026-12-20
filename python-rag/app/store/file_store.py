"""原始文档落盘（P05）：边收边写 + 收完校验 SHA-256。

数据归属：``storage/documents/`` 只由 Python 读写（02 §3.4 B-08 / NFR-25）。
Java 只负责「读本地文件 → 分块发送」，不在这儿写任何东西。

目录约定：``{root}/{doc_id}/original{suffix}``，``doc_id`` 是 Java 生成的 UUID。
两个关键实现选择：

1. **先写 ``.part`` 再 ``os.replace``**：中途断流时目标目录里不会出现半截
   ``original.md``，管理后台/运维不会被一个"看起来成功"的文件误导。
2. **摘要按落盘文件重算**：写完 ``fsync`` 后从磁盘读回来算 SHA-256，再和
   ``DocumentChunk.sha256`` 比对。用户上传的原文件已经不可见了，「声明值 vs 实际落盘」
   才是真正需要证明的事——也顺带覆盖了磁盘写坏这种极端情况。
"""

from __future__ import annotations

import hashlib
import os
import re
import shutil
from collections.abc import Iterator
from dataclasses import dataclass
from pathlib import Path

# doc_id 直接进路径，必须挡住穿越（``../x``）与绝对路径。Java 侧生成的是 UUID，
# 这里仍按白名单校验：契约上要求 UUID，但 Python 不该假设调用方一定守规矩。
_DOC_ID_RE = re.compile(r"^[A-Za-z0-9._-]{1,64}$")

_ALLOWED_SUFFIXES = frozenset({".md", ".txt", ".pdf", ".docx"})

_CHUNK_SIZE = 1 << 20  # 算摘要时每次读 1 MB，避免整文件进内存


class FileStoreError(RuntimeError):
    """落盘过程中的可预期失败（磁盘满、无权限、最终文件写入失败等）。"""


def sha256_of_file(path: Path) -> str:
    """流式计算文件 SHA-256（十六进制小写，与 proto ``DocumentChunk.sha256`` 同口径）。"""
    digest = hashlib.sha256()
    with path.open("rb") as fh:
        for block in iter(lambda: fh.read(_CHUNK_SIZE), b""):
            digest.update(block)
    return digest.hexdigest()


def _safe_doc_id(doc_id: str) -> str:
    if not doc_id or not _DOC_ID_RE.fullmatch(doc_id) or doc_id.endswith("."):
        raise FileStoreError(f"非法的 document_id：{doc_id!r}（只允许字母数字 . _ -，长度 ≤64）")
    return doc_id


def _safe_suffix(file_name: str) -> str:
    suffix = Path(file_name).suffix.lower()
    if suffix not in _ALLOWED_SUFFIXES:
        raise FileStoreError(
            f"不支持的文件扩展名：{file_name!r}（支持 {' / '.join(sorted(_ALLOWED_SUFFIXES))}）"
        )
    return suffix


@dataclass(frozen=True)
class StoredFile:
    """一份已完整落盘并通过摘要校验的原始文档。"""

    doc_id: str
    path: Path
    size_bytes: int
    sha256: str


class FileStore:
    """原始文档存储的门面：把根目录与「一次接收」解耦，便于测试注入临时目录。"""

    def __init__(self, root: str | Path) -> None:
        self.root = Path(root)

    def incoming(self, doc_id: str, file_name: str) -> IncomingFile:
        """开启一次接收（尚未创建目录/临时文件，``begin()`` 才真正落盘）。"""
        return IncomingFile(self.root, doc_id, file_name)

    def remove_document(self, doc_id: str) -> bool:
        """删除整份文档目录（P10 删除链路复用）。"""
        return remove_document_dir(self.root, doc_id)

    def document_dir(self, doc_id: str) -> Path:
        return self.root / _safe_doc_id(doc_id)


class IncomingFile:
    """接收中的文档：``begin()`` 建目录与 ``.part`` 文件，``append()`` 边收边写。

    用法（Python 侧 ``IngestDocument`` 的唯一入口）::

        with IncomingFile(root, doc_id, file_name) as incoming:
            for chunk in stream:
                incoming.append(chunk)
            stored = incoming.finalize(expected_sha256=..., expected_size=...)

    ``with`` 退出时若没走到 ``finalize()``，会自动 ``abort()`` 清理半成品——
    异常路径不需要逐个记得清理。
    """

    def __init__(self, root: str | Path, doc_id: str, file_name: str) -> None:
        self.doc_id = _safe_doc_id(doc_id)
        self.suffix = _safe_suffix(file_name)
        self.root = Path(root)
        self.doc_dir = self.root / self.doc_id
        self.part_path = self.doc_dir / f"original{self.suffix}.part"
        self.final_path = self.doc_dir / f"original{self.suffix}"
        self._fh = None  # 延迟到 begin() 打开，构造阶段不做 IO
        self._written = 0
        self._promoted = False
        self.cleanup_failed = False

    # ------------------------------------------------------------- 上下文管理
    def __enter__(self) -> "IncomingFile":
        return self.begin()

    def __exit__(self, exc_type, exc, tb) -> None:
        if not self._promoted:
            self.abort()

    # ------------------------------------------------------------------ 写入
    def begin(self) -> "IncomingFile":
        try:
            self.doc_dir.mkdir(parents=True, exist_ok=True)
            self._fh = self.part_path.open("wb")
        except OSError as exc:
            raise FileStoreError(f"无法在 {self.doc_dir} 建立临时文件：{exc}") from exc
        return self

    def append(self, data: bytes) -> int:
        """写入一块内容。返回累计写入字节数（供 ``size_bytes`` 校验）。"""
        if self._fh is None:
            raise FileStoreError("IncomingFile 未 begin() 就写入")
        try:
            self._fh.write(data)
        except OSError as exc:
            raise FileStoreError(f"写入 {self.part_path} 失败：{exc}") from exc
        self._written += len(data)
        return self._written

    @property
    def written(self) -> int:
        return self._written

    # ---------------------------------------------------------------- 收尾
    def finalize(self, *, expected_sha256: str, expected_size: int | None = None) -> StoredFile:
        """``fsync`` → 重算摘要 → 比对 → ``os.replace`` 成正式文件。

        任一步不通过都抛 :class:`FileStoreError`，并保证不留下正式文件
        （``.part`` 由调用方的 ``with`` 清理）。
        """
        if self._fh is None:
            raise FileStoreError("IncomingFile 未 begin() 就 finalize()")

        try:
            self._fh.flush()
            os.fsync(self._fh.fileno())
            self._fh.close()
        except OSError as exc:
            raise FileStoreError(f"刷盘 {self.part_path} 失败：{exc}") from exc
        finally:
            self._fh = None

        actual_size = self.part_path.stat().st_size

        if expected_size is not None and actual_size != expected_size:
            raise FileStoreError(
                f"文件大小不符：声明 {expected_size} 字节，实际收到 {actual_size} 字节"
            )

        declared = (expected_sha256 or "").strip().lower()
        if not declared:
            raise FileStoreError("最后一块缺少 sha256，无法校验完整性")

        actual = sha256_of_file(self.part_path)
        if actual != declared:
            raise FileStoreError(
                f"SHA-256 不符：声明 {declared}，落盘 {actual}"
            )

        try:
            os.replace(self.part_path, self.final_path)
        except OSError as exc:
            raise FileStoreError(f"无法将 {self.part_path} 落为 {self.final_path}：{exc}") from exc

        self._promoted = True
        return StoredFile(
            doc_id=self.doc_id,
            path=self.final_path,
            size_bytes=actual_size,
            sha256=actual,
        )

    def abort(self) -> None:
        """丢弃半成品。幂等。"""
        if self._fh is not None:
            try:
                self._fh.close()
            except OSError:
                pass
            self._fh = None
        try:
            self.part_path.unlink(missing_ok=True)
        except OSError:
            self.cleanup_failed = True

    def cleanup_final(self) -> None:
        """删除已经落盘的正式文件（入库处理失败时用），并把空目录一并清掉。"""
        try:
            if self._promoted:
                (self.doc_dir / 'preview.json').unlink(missing_ok=True)
                self.final_path.unlink(missing_ok=True)
                self._promoted = False
        except OSError:
            self.cleanup_failed = True
        self._remove_dir_if_empty()

    def _remove_dir_if_empty(self) -> None:
        try:
            if self.doc_dir.is_dir() and not any(self.doc_dir.iterdir()):
                self.doc_dir.rmdir()
        except OSError:
            pass


def remove_document_dir(root: str | Path, doc_id: str) -> bool:
    """按 ``doc_id`` 删掉整份原文目录（P10 的删除链路复用），返回是否真的删了东西。"""
    doc_dir = Path(root) / _safe_doc_id(doc_id)
    try:
        doc_dir.lstat()
    except FileNotFoundError:
        return False
    # 不跟随目录链接，也不将权限错误误判为目录已不存在。
    if doc_dir.is_symlink() or doc_dir.resolve().parent != Path(root).resolve():
        raise FileStoreError("原文目录不在预期存储位置")
    shutil.rmtree(doc_dir, ignore_errors=False)
    try:
        doc_dir.lstat()
    except FileNotFoundError:
        return True
    raise FileStoreError("原文目录清理后仍存在")


def iter_document_files(root: str | Path) -> Iterator[Path]:
    """列出已落盘的全部原始文件（运维核对用，不参与主链路）。"""
    base = Path(root)
    if not base.is_dir():
        return
    for doc_dir in sorted(p for p in base.iterdir() if p.is_dir()):
        for path in sorted(doc_dir.glob("original.*")):
            if not path.name.endswith(".part"):
                yield path
