"""Stage-specific tool policy. Only the runtime selects workspace and judge limits."""
from dataclasses import dataclass
import re
from typing import Annotated, Literal

from pydantic import BaseModel, ConfigDict, Field, ValidationError, field_validator, StringConstraints

from .knowledge.cards import METHODS


class Empty(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)


class Source(Empty):
    source: str = Field(min_length=1, max_length=16384)


Text = Annotated[str, StringConstraints(min_length=1, max_length=4096, pattern=r"\S")]


class Draft(Source):
    input_domain: Text
    objective: Text
    sample_input: Text
    sample_output: Text


class Statement(Empty):
    title: str = Field(max_length=120, pattern=r"\S")
    statement: Text
    input_format: Text
    output_format: Text
    editorial: Text
    proof: Text
    complexity: Text


class Transition(Empty):
    target: Literal["MODEL"]


class Search(Empty):
    topic: str = Field(json_schema_extra={"enum": list(METHODS)})

    @field_validator("topic")
    @classmethod
    def known_topic(cls, value):
        if value not in METHODS:
            raise ValueError("Unknown topic")
        return value


@dataclass(frozen=True)
class Tool:
    arguments: type[BaseModel]
    description: str

    def schema(self, name):
        return {"type": "function", "function": {
            "name": name, "description": self.description,
            "parameters": self.arguments.model_json_schema(),
        }}


TOOLS = {
    "propose_std": Tool(Draft, "Submit full C++17, math specification and one public example with predicted integer output."),
    "write_statement": Tool(Statement, "Write Chinese problem and solution. Runtime attaches the verified sample separately."),
    "search_knowledge": Tool(Search, "Look up an abstract algorithm method. Use only if needed."),
    "write_artifact": Tool(Source, "Write a complete C++17 source file, replacing any faulty version."),
    "read_artifact": Tool(Empty, "Read the current candidate source."),
    "compile": Tool(Empty, "Compile the current C++17 source in the judge sandbox."),
    "run": Tool(Empty, "Run the current compiled program against the acceptance sample."),
    "request_transition": Tool(Transition, "Move to MODEL after a successful sample run."),
}


def available(state, role="explorer"):
    if role != "explorer" or state.status != "RUNNING":
        return []
    if state.drafting:
        if state.phase == "AUTHORING" and state.passed and state.program:
            return ["write_statement"]
        if state.phase != "EXPLORING":
            return []
        if not state.source or state.needs_repair:
            return ["propose_std"] + (["search_knowledge"] if state.searches < 2 else [])
        return ["run"] if state.program else ["compile"]
    if state.phase != "EXPLORING":
        return []
    if state.passed:
        return ["request_transition"]
    extra = ["search_knowledge"] if state.searches < 2 else []
    if not state.source:
        return ["write_artifact", *extra]
    if state.needs_repair:
        return ["write_artifact", "read_artifact", *extra]
    if state.program:
        return ["run"]
    return ["compile", "read_artifact"]


class Denied(Exception):
    pass


def validate(state, call, role="explorer"):
    if not isinstance(call, dict) or set(call) != {"name", "arguments"}:
        raise Denied("INVALID_CALL")
    name = call["name"]
    if not isinstance(name, str) or name not in TOOLS:
        raise Denied("UNKNOWN_TOOL")
    if name not in available(state, role):
        raise Denied("TOOL_FORBIDDEN")
    try:
        args = TOOLS[name].arguments.model_validate(call["arguments"])
        if isinstance(args, (Draft, Statement)):
            if any("\x00" in v or len(v.encode()) > (16384 if k == "source" else 8192)
                   for k, v in args.model_dump().items()):
                raise Denied("INVALID_ARGUMENTS")
        if isinstance(args, Draft):
            if not re.fullmatch(r"-?[0-9]+", args.sample_output.strip()):
                raise Denied("EXPECTED_SINGLE_INTEGER")
        if isinstance(args, Source) and (not args.source.strip() or len(args.source.encode()) > 16384):
            raise Denied("INVALID_ARGUMENTS")
    except (ValidationError, UnicodeError):
        raise Denied("INVALID_ARGUMENTS") from None
    return name, args


def execute(name, args, state, judge, request_id, retriever=None):
    if name == "propose_std":
        return "STD_PROPOSED", args.model_dump()
    if name == "write_statement":
        return "DRAFT_SUBMITTED", args.model_dump()
    if name == "search_knowledge":
        from .context import lookup
        ids, mode = lookup(retriever, args.topic)
        return "KNOWLEDGE_SEARCHED", {"ids": ids, "mode": mode, "topic": args.topic}
    if name == "write_artifact":
        return "WRITE_PRIMARY", {"source": args.source}
    if name == "read_artifact":
        return "READ_PRIMARY", {"feedback": state.source}
    if name == "compile":
        return judge.compile(state.task_id, request_id, state.source)
    if name == "run":
        if state.drafting:
            return judge.sample(state.task_id, request_id, state.program,
                                state.spec["sample_input"], state.spec["sample_output"])
        return judge.run(state.task_id, request_id, state.program)
    if name == "request_transition" and state.passed:
        return "MODEL_READY", {}
    raise Denied("TOOL_FORBIDDEN")
