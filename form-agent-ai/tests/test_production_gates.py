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

