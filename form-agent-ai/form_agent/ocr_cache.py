"""Bounded in-process OCR cache for single-user development.
Does not persist source files or cache across replicas. Use only with synthetic/deidentified input."""
import copy
import hashlib
import os
import threading
from collections import OrderedDict
from .document import from_glm_ocr

_lock = threading.Lock()
_cache = OrderedDict()
MAX_ENTRIES = 32
MAX_CHARS = 2_000_000
def parse_cached(gateway, data_uri):
    key = hashlib.sha256(("glm-ocr-adapter-v1\n"+gateway.base+"\n"+os.getenv("GLM_OCR_MODEL","glm-ocr")+"\n"+data_uri).encode()).hexdigest()
    with _lock:
        if key in _cache:
            _cache.move_to_end(key)
            return copy.deepcopy(_cache[key]), True
    blocks = from_glm_ocr(gateway.ocr(data_uri))
    if sum(len(b["text"]) for b in blocks) <= MAX_CHARS:
        with _lock:
            _cache[key] = copy.deepcopy(blocks)
            _cache.move_to_end(key)
            while len(_cache) > MAX_ENTRIES:
                _cache.popitem(last=False)
    return blocks, False
