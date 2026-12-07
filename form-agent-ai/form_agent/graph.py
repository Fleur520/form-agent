from typing import TypedDict
from langgraph.graph import StateGraph, START, END
from .compiler import compile_form, messages_for
from .document import mock_extract
from .gateway import GlmGateway
from .validation import validate_draft
from .planner import extract_groups

class State(TypedDict, total=False):
    fields: list
    domain: str
    extraction_rules: str
    blocks: list
    artifact: dict
    result: dict
    draft: dict

def compile_node(state):
    return {"artifact": compile_form(state["fields"],state.get("domain",""),state.get("extraction_rules",""))}

def extract_node(state):
    gateway = GlmGateway()
    if gateway.mode == "mock":
        result = mock_extract(state["fields"], state["blocks"])
    elif gateway.mode == "live":
        result = extract_groups(state["artifact"], state["blocks"])
    else:
        raise ValueError("Invalid GLM_MODE")
    return {"result": result}

def validate_node(state):
    return {"draft": validate_draft(state["artifact"], state["blocks"], state["result"])}

builder = StateGraph(State)
builder.add_node("compile", compile_node)
builder.add_node("extract", extract_node)
builder.add_node("validate", validate_node)
builder.add_edge(START, "compile")
builder.add_edge("compile", "extract")
builder.add_edge("extract", "validate")
builder.add_edge("validate", END)
graph = builder.compile()
