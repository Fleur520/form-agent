"""Bounded in-process OCR cache for single-user development.
PostgreSQL checkpoint is optional; local cache is bounded. Use only with synthetic/deidentified input."""
import copy
import hashlib
import os
import threading
import time
from collections import OrderedDict
from .document import from_glm_ocr

_lock = threading.Lock()
_cache = OrderedDict()
MAX_ENTRIES = 32
MAX_CHARS = 2_000_000
def _db():
    if not os.getenv("OCR_DB_HOST"):
        return None
    import psycopg
    return psycopg.connect(host=os.environ["OCR_DB_HOST"],dbname=os.environ["OCR_DB_NAME"],
        user=os.environ["OCR_DB_USER"],password=os.environ["OCR_DB_PASSWORD"],connect_timeout=5)

def _read_checkpoint(key):
    connection=_db()
    if connection is None:return None
    with connection:
        row=connection.execute("SELECT blocks_json FROM ocr_checkpoint WHERE cache_key=%s AND created_at>now()-interval '7 days'",(key,)).fetchone()
        return row[0] if row else None

def _write_checkpoint(key,blocks):
    connection=_db()
    if connection is None:return
    from psycopg.types.json import Jsonb
    with connection:
        connection.execute("DELETE FROM ocr_checkpoint WHERE created_at<now()-interval '7 days'")
        connection.execute("INSERT INTO ocr_checkpoint(cache_key,blocks_json) VALUES(%s,%s) ON CONFLICT(cache_key) DO UPDATE SET blocks_json=excluded.blocks_json,created_at=now()",(key,Jsonb(blocks)))

def parse_cached(gateway, data_uri):
    key = hashlib.sha256(("glm-ocr-adapter-v2\n"+gateway.base+"\n"+os.getenv("GLM_OCR_MODEL","glm-ocr")+"\n"+data_uri).encode()).hexdigest()
    with _lock:
        if key in _cache:
            timestamp,blocks=_cache[key]
            if time.monotonic()-timestamp<86400*7:
                _cache.move_to_end(key)
                return copy.deepcopy(blocks), True
            del _cache[key]
    persisted=_read_checkpoint(key)
    if persisted is not None:return persisted, True
    blocks = from_glm_ocr(gateway.ocr(data_uri))
    if sum(len(b["text"]) for b in blocks) <= MAX_CHARS:
        _write_checkpoint(key,blocks)
        with _lock:
            _cache[key] = (time.monotonic(),copy.deepcopy(blocks))
            _cache.move_to_end(key)
            while len(_cache) > MAX_ENTRIES:
                _cache.popitem(last=False)
    return blocks, False
