from typing import TypedDict
from langgraph.graph import StateGraph, START, END
from .compiler import compile_form, messages_for
from .document import mock_extract
from .gateway import GlmGateway
from .validation import validate_draft

class State(TypedDict, total=False):
    fields: list
    blocks: list
    artifact: dict
    result: dict
    draft: dict

def compile_node(state):
    return {"artifact": compile_form(state["fields"])}

def extract_node(state):
    gateway = GlmGateway()
    if gateway.mode == "mock":
        result = mock_extract(state["fields"], state["blocks"])
    elif gateway.mode == "live":
        result = gateway.extract(messages_for(state["artifact"], state["blocks"]))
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
