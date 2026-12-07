import os
import json
import httpx

class GlmGateway:
    def __init__(self):
        self.mode = os.getenv("GLM_MODE", "mock")
        self.base = os.getenv("GLM_BASE_URL", "https://open.bigmodel.cn/api/paas/v4/").rstrip("/") + "/"
        self.key = os.getenv("GLM_API_KEY", "")

    def _post(self, endpoint, payload):
        if self.mode != "live" or not self.key:
            raise ValueError("Live mode and a standard GLM API key are required")
        # Do not log requests, response text or credentials. No implicit paid retries.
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

    def extract(self, messages):
        response = self._post("chat/completions", {
            "model": os.getenv("GLM_TEXT_MODEL", "glm-5.3-flash"),
            "messages": messages, "response_format": {"type": "json_object"},
            "max_tokens": 4096, "stream": False
        })
        choice = response["choices"][0]
        if choice.get("finish_reason") != "stop":
            raise ValueError("Model response incomplete")
        return json.loads(choice["message"]["content"])
