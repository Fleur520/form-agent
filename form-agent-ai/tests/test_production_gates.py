from form_agent.usage import counts
from form_agent.privacy import has_identifiers

def test_usage_unknown_not_zero():
    assert counts({})==(None,None,None)
    assert counts({"usage":{"prompt_tokens":2,"completion_tokens":3,"total_tokens":5}})==(2,3,5)
    assert counts({"usage":{"total_tokens":True}})==(None,None,None)
def test_synthetic_screen():
    for text in ["姓名：测试","联系电话: 123","Patient Name: Test","abc@example.invalid","住院号: x"]:
        assert has_identifiers(text)
    assert not has_identifiers("Subject: DEMO01\nCREA | 1.2 | mg/dL")



def test_gateway_usage_success_failure_and_no_retry(monkeypatch):
    import pytest
    from form_agent import gateway
    monkeypatch.setenv("GLM_MODE","live")
    monkeypatch.setenv("GLM_API_KEY","synthetic-unit-test-not-a-real-key")
    calls=[]; events=[]
    monkeypatch.setattr(gateway,"record",lambda *args:events.append(args))
    g=gateway.GlmGateway()
    def send(endpoint,payload):
        calls.append(endpoint)
        return {"usage":{"prompt_tokens":10,"completion_tokens":2,"total_tokens":12},
                "choices":[{"finish_reason":"stop","message":{"content":"{\"rows\":[]}"}}]}
    monkeypatch.setattr(g,"_send",send)
    assert g.extract([])=={"rows":[]}
    assert calls==["chat/completions"]
    assert events[0][2] is True and counts(events[0][4])==(10,2,12)
    def fail(endpoint,payload):
        calls.append(endpoint)
        raise RuntimeError("synthetic provider error")
    monkeypatch.setattr(g,"_send",fail)
    with pytest.raises(RuntimeError):g.extract([])
    assert calls==["chat/completions","chat/completions"]
    assert events[1][2] is False and counts(events[1][4])==(None,None,None)
