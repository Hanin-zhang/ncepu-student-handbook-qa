"""单进程防重放。固定 TTL + 单调时钟使插入顺序与到期顺序相同。"""
import asyncio
import logging
import time
from collections import OrderedDict


class NonceCache:
    def __init__(self, ttl: int, capacity: int, clock=time.monotonic):
        self._ttl = ttl
        self._capacity = capacity
        self._clock = clock
        self._warned = False
        self._entries: OrderedDict[str, float] = OrderedDict()
        self._lock = asyncio.Lock()

    async def consume(self, nonce: str) -> bool:
        # 临界区没有网络 I/O。每次调用清理过期前缀，空闲期间无需后台任务。
        async with self._lock:
            now = self._clock()
            while self._entries and next(iter(self._entries.values())) <= now:
                self._entries.popitem(last=False)
            if len(self._entries) >= self._capacity * .8:
                if not self._warned:
                    logging.getLogger(__name__).warning("nonce cache usage >=80%% capacity=%d", self._capacity)
                    self._warned = True
            elif len(self._entries) < self._capacity * .7:
                self._warned = False
            if nonce in self._entries:
                return False
            if len(self._entries) >= self._capacity:
                raise OverflowError("nonce cache full")
            self._entries[nonce] = now + self._ttl
            return True
