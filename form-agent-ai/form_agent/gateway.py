import os
import json
import httpx
import threading
import time
from .usage import record

# Bound simultaneous cloud requests within this process; multiple replicas need shared limits.
_GATE = threading.BoundedSemaphore(max(1,min(16,int(os.getenv("GLM_MAX_CONCURRENCY","4")))))

class GlmGateway:
    def __init__(self):
        self.mode = os.getenv("GLM_MODE", "mock")
        self.base = os.getenv("GLM_BASE_URL", "https://open.bigmodel.cn/api/paas/v4/").rstrip("/") + "/"
        self.key = os.getenv("GLM_API_KEY", "")

    def _post(self, endpoint, payload):
        if self.mode != "live" or not self.key:
            raise ValueError("Live mode and a standard GLM API key are required")
        # Do not log requests, response text or credentials. No implicit paid retries.
        if not _GATE.acquire(timeout=30):
            raise ValueError("Model concurrency limit reached")
        started=time.monotonic();response=None;ok=False
        try:
            response=self._send(endpoint,payload);ok=True
            return response
        finally:
            _GATE.release()
            record(endpoint,payload.get('model','unknown'),ok,int((time.monotonic()-started)*1000),response)

    def _send(self, endpoint, payload):
        with httpx.Client(timeout=httpx.Timeout(120.0, connect=10.0), follow_redirects=False) as client:
            response = client.post(self.base + endpoint,
                headers={"Authorization": "Bearer " + self.key}, json=payload)
            response.raise_for_status()
            return response.json()

    def ocr(self, data_uri):
        return self._post("layout_parsing", {
            "model": os.getenv("GLM_OCR_MODEL", "glm-ocr"),
            "file": data_uri, "return_crop_images": False,
            "need_layout_visualization": False
        })

    def extract(self, messages, max_tokens=4096, model=None):
        response = self._post("chat/completions", {
            "model": model or os.getenv("GLM_TEXT_MODEL", "glm-5.3-flash"),
            "messages": messages, "response_format": {"type": "json_object"},
            "max_tokens": max_tokens, "stream": False
        })
        choice = response["choices"][0]
        if choice.get("finish_reason") != "stop":
            raise ValueError("Model response incomplete")
        return json.loads(choice["message"]["content"])
