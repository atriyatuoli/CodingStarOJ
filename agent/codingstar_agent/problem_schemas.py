from __future__ import annotations

import re
import hashlib
import unicodedata
from dataclasses import dataclass
from typing import Any

from .schemas import ValidationError, validate_input_spec

ALLOWED_LANGUAGES = {"JAVA21", "CPP17", "C17", "PYTHON3"}
ALLOWED_DIFFICULTIES = {"EASY", "MEDIUM", "HARD"}
OUTPUT_MODES = {"EXACT"}
ALLOWED_CATEGORIES = {
    "MINIMUM", "MAXIMUM", "BOUNDARY", "NORMAL", "ADVERSARIAL", "RANDOM", "STRUCTURE"
}
ALLOWED_EVIDENCE_TYPES = {
    "EXECUTABLE_ORACLE", "INDEPENDENT_ALGORITHM", "MATHEMATICAL_INVARIANT", "HUMAN_REVIEW"
}
ALLOWED_REPAIR_TARGETS = {
    "DRAFT", "SOLUTION_PLAN", "CORRECTNESS_EVIDENCE",
    "VALIDATOR", "SOLUTIONS", "TEST_CASES",
}
FORBIDDEN_OUTPUT_FIELDS = {
    "expectedOutput", "officialOutput", "standardAnswer", "answer", "answers", "expectedAnswers"
}
MAX_TOPIC_LENGTH = 1000
MAX_REQUIREMENTS_LENGTH = 2000
MAX_TEST_CASES = 30
MIN_SAMPLES = 2
MAX_SAMPLES = 5
MAX_SOLUTIONS = 4
MAX_SOURCE_LENGTH = 131072
MAX_SAMPLE_BYTES = 1048576
MAX_STATEMENT_LENGTH = 100000
MAX_TEST_INPUT_BYTES = 65536
MAX_EVIDENCE_ITEMS = 4
MAX_EVIDENCE_TEXT = 8000
MAX_REVIEW_ISSUES = 16
MAX_REVIEW_ISSUE = 1000
MAX_REVIEW_GUIDANCE = 5000


class ReviewError(ValidationError):
    def __init__(self, rule, message):
        self.rule = rule
        super().__init__(message)

# Keep the candidate problem-key contract identical to the Java problem API.
PROBLEM_KEY_REGEX = r"^[a-z0-9]+(?:-[a-z0-9]+)*$"
PROBLEM_KEY_PATTERN = re.compile(PROBLEM_KEY_REGEX)

# These are the Java Character.isWhitespace() exclusions used by
# String.stripTrailing(). Keep this local to the new workflow so the legacy
# test-case endpoint keeps its existing implementation and contract.
_JAVA_NON_BREAKING_SPACES = {0x00A0, 0x2007, 0x202F}


def _obj(value: Any, fields: set[str], name: str) -> dict[str, Any]:
    if not isinstance(value, dict):
        raise ValidationError(f"{name} must be an object")
    unknown = set(value) - fields
    if unknown:
        raise ValidationError(f"{name} contains unknown fields: {sorted(unknown)}")
    _reject_forbidden_fields(value, name)
    return value


def _reject_forbidden_fields(value: Any, path: str = "value") -> None:
    if isinstance(value, dict):
        forbidden = set(value) & FORBIDDEN_OUTPUT_FIELDS
        if forbidden:
            raise ValidationError(f"{path} contains forbidden official-answer fields: {sorted(forbidden)}")
        for key, item in value.items():
            _reject_forbidden_fields(item, f"{path}.{key}")
    elif isinstance(value, list):
        for index, item in enumerate(value):
            _reject_forbidden_fields(item, f"{path}[{index}]")


def _str(value: Any, name: str, max_length: int, required: bool = True) -> str:
    if value is None and not required:
        return ""
    if not isinstance(value, str) or (required and not value.strip()):
        raise ValidationError(f"{name} must be a string")
    if len(value) > max_length:
        raise ValidationError(f"{name} is too long")
    return value


def _int(value: Any, name: str, minimum: int, maximum: int) -> int:
    if not isinstance(value, int) or isinstance(value, bool) or not minimum <= value <= maximum:
        raise ValidationError(f"{name} must be between {minimum} and {maximum}")
    return value


def _java_is_whitespace(character: str) -> bool:
    code_point = ord(character)
    if 0x0009 <= code_point <= 0x000D or 0x001C <= code_point <= 0x001F:
        return True
    return (
        unicodedata.category(character) in {"Zs", "Zl", "Zp"}
        and code_point not in _JAVA_NON_BREAKING_SPACES
    )


def _java_strip_trailing(value: str) -> str:
    end = len(value)
    while end > 0 and _java_is_whitespace(value[end - 1]):
        end -= 1
    return value[:end]


class DuplicateTestInput(ValidationError):
    pass


class InputSpecMismatch(ValidationError):
    """Only deterministic validator facts may enter the operational log."""

    def __init__(self, location, violations, input_data, spec):
        super().__init__(f"{location} violates InputSpec: {', '.join(violations)}")
        self.diagnostic = {"rule": violations[0], "location": location}
        if violations[0] != "TOKEN_COUNT":
            return
        from .workflow import _fixed_widths, _java_tokenize, normalize_line_endings

        lines = normalize_line_endings(input_data).split("\n")
        if lines and lines[-1] == "":
            lines.pop()
        for index, values, _, expected, _ in _fixed_widths(lines, spec["lines"]):
            if expected is not None and expected != len(values):
                self.diagnostic.update(line=index + 1, expectedTokens=expected, actualTokens=len(values))
                return
        # Only a single repeated suffix has an unambiguous row-to-rule mapping.
        rules = spec["lines"]
        if not rules or rules[-1]["repeat"] == "1" or any(r["repeat"] != "1" for r in rules[:-1]):
            return
        expected = len(rules[-1]["tokens"])
        for index in range(len(rules) - 1, len(lines)):
            actual = len(_java_tokenize(lines[index]))
            if actual != expected:
                self.diagnostic.update(line=index + 1, expectedTokens=expected, actualTokens=actual)
                break

    def sample_feedback(self) -> str:
        facts = self.diagnostic
        match = re.fullmatch(r"problem\.samples\[(\d+)\]\.inputData", facts["location"])
        if not match or "line" not in facts:
            return ""
        return (f"Earlier draft sample {int(match[1]) + 1}, line {facts['line']}: "
                f"expected {facts['expectedTokens']} tokens, got {facts['actualTokens']}. "
                "Keep the intended task. Reconcile the input description, rules and all examples. "
                "Return exactly one JSON object with no trailing characters.")


def canonical_input(value: str) -> str:
    """Return Java's duplicate-check canonical form for the new workflow.

    This intentionally preserves internal spaces and line structure. It only
    normalizes CRLF/CR line endings, strips trailing Java whitespace, and adds
    one final newline, matching TestCaseInputNormalizer in the Java backend.
    """
    normalized = value.replace("\r\n", "\n").replace("\r", "\n")
    return _java_strip_trailing(normalized) + "\n"


_NON_CANONICAL_OUTPUT_PATTERNS = (
    re.compile(r"\bany\s+(?:one|valid|pair|answer|solution|order|arrangement|permutation)\b", re.IGNORECASE),
    re.compile(r"\barbitrary\s+(?:valid\s+)?(?:answer|solution|pair|output)\b", re.IGNORECASE),
    re.compile(r"\b(?:multiple|several)\s+(?:valid\s+)?(?:answers?|solutions?|pairs?|outputs?).{0,80}\b(?:accepted|valid)\b", re.IGNORECASE),
    re.compile(r"\b(?:in\s+)?any\s+order\b", re.IGNORECASE),
    re.compile(r"\u4efb\u610f(?:\u4e00\u4e2a|\u4e00\u7ec4|\u4e00\u79cd)?(?:\u7b54\u6848|\u89e3|\u65b9\u6848|\u914d\u5bf9|\u4e0b\u6807|\u987a\u5e8f|\u6392\u5217)|\u4efb\u9009(?:\u4e00\u4e2a|\u4e00\u7ec4|\u4e00\u79cd)?(?:\u7b54\u6848|\u89e3|\u65b9\u6848)", re.IGNORECASE),
)


def _validate_exact_output_contract(output_description: str) -> None:
    """Reject output descriptions that require a special judge or allow ties.

    The current OJ quality gate uses the normalized exact-output comparator and
    does not yet persist/run generated output checkers. Every generated problem
    therefore needs one canonical output for each legal input. A tie-break is
    fine; an unrestricted "any valid answer" policy is not.
    """
    if any(pattern.search(output_description) for pattern in _NON_CANONICAL_OUTPUT_PATTERNS):
        raise ValidationError(
            "problem.outputDescription must define one canonical output; "
            "multiple valid outputs require a deterministic tie-break"
        )
def _input_spec_violations(input_data: str, spec: dict[str, Any]) -> list[str]:
    """Mirror Java InputSpecValidator for candidate samples and test inputs.

    This helper is intentionally local to the whole-problem workflow.  The
    legacy AI test-case workflow keeps its existing validation path unchanged.
    Semantic rules remain reviewer/validator responsibilities, matching Java.
    """
    # Reuse the already parity-tested Java-compatible line/token matcher without
    # changing the legacy GenerationWorkflow contract.  The import is local to
    # avoid introducing a module-import cycle during server startup.
    from .workflow import _java_tokenize, _validate_lines, normalize_line_endings

    try:
        byte_length = len(input_data.encode("utf-8"))
    except UnicodeEncodeError:
        return ["INVALID_UTF8"]

    violations: list[str] = []
    if spec["maxBytes"] is not None and byte_length > spec["maxBytes"]:
        violations.append("MAX_BYTES")

    minimum_lines = sum(0 if rule["repeat"] == "*" else 1 for rule in spec["lines"])
    if input_data == "" and minimum_lines > 0:
        violations.append("EMPTY_INPUT")
        return list(dict.fromkeys(violations))

    if input_data == "":
        lines: list[str] = []
    else:
        normalized = normalize_line_endings(input_data)
        lines = normalized.split("\n")
        if lines and lines[-1] == "":
            lines.pop()

    total_tokens = sum(len(_java_tokenize(line)) for line in lines)
    if spec["maxTotalTokens"] is not None and total_tokens > spec["maxTotalTokens"]:
        violations.append("MAX_TOTAL_TOKENS")
    violations.extend(_validate_lines(lines, spec["lines"]))
    return list(dict.fromkeys(violations))


def _require_input_spec_match(input_data: str, spec: dict[str, Any], location: str) -> None:
    violations = _input_spec_violations(input_data, spec)
    if violations:
        raise InputSpecMismatch(location, violations, input_data, spec)


def normalize_generated_problem_key(value: Any, title: Any = None) -> Any:
    """Return a Java-compatible slug for a model-generated problem key.

    ``problemKey`` is an internal identifier, not user-facing statement text.
    Models frequently return a title-like value here (for example ``A + B`` or
    a Chinese title) even when the JSON schema asks for a slug.  Rejecting the
    whole workflow for that formatting mistake makes the expensive generation
    pipeline unnecessarily brittle.  Normalize only string keys at the Agent
    boundary; missing/non-string values are deliberately left untouched so the
    strict schema validator still rejects malformed candidates.

    The Java backend remains strict and receives only the normalized result.
    Non-ASCII-only titles use a short deterministic hash suffix rather than an
    empty or ambiguous identifier.  Database uniqueness is still enforced by
    Java when the draft is materialized.
    """
    if not isinstance(value, str) or PROBLEM_KEY_PATTERN.fullmatch(value) is not None:
        return value

    source = title if isinstance(title, str) and title.strip() else value
    ascii_source = unicodedata.normalize("NFKD", source).encode("ascii", "ignore").decode("ascii")
    slug = re.sub(r"[^A-Za-z0-9]+", "-", ascii_source).strip("-").lower()
    slug = re.sub(r"-+", "-", slug)

    if not slug:
        digest_source = f"{value}\x00{title if isinstance(title, str) else ''}"
        slug = f"ai-problem-{hashlib.sha256(digest_source.encode('utf-8')).hexdigest()[:16]}"
    elif len(slug) > 64:
        digest = hashlib.sha256(source.encode("utf-8")).hexdigest()[:16]
        slug = f"{slug[:47].rstrip('-')}-{digest}"

    # The fallback and truncation logic above are designed to satisfy this
    # contract; keep a defensive fallback so future edits cannot return an
    # invalid identifier.
    if PROBLEM_KEY_PATTERN.fullmatch(slug) is None:
        digest = hashlib.sha256(str(source).encode("utf-8")).hexdigest()[:16]
        slug = f"ai-problem-{digest}"
    return slug


def normalize_problem_key_in_candidate(value: Any) -> Any:
    """Copy a candidate draft/package and normalize only ``problem.problemKey``."""
    if not isinstance(value, dict) or not isinstance(value.get("problem"), dict):
        return value
    problem = value["problem"]
    if not isinstance(problem.get("problemKey"), str):
        return value
    normalized = normalize_generated_problem_key(problem["problemKey"], problem.get("title"))
    if normalized == problem["problemKey"]:
        return value
    candidate = dict(value)
    candidate_problem = dict(problem)
    candidate_problem["problemKey"] = normalized
    candidate["problem"] = candidate_problem
    return candidate


@dataclass(frozen=True)
class ProblemGenerationRequest:
    topic_hint: str
    difficulty: str
    target_languages: tuple[str, ...]
    test_case_count: int
    additional_requirements: str
    seed: int | None

    @classmethod
    def from_json(cls, value: Any) -> "ProblemGenerationRequest":
        root = _obj(value, {"request"}, "problem generation request")
        data = _obj(root.get("request"), {
            "topicHint", "difficulty", "targetLanguages", "testCaseCount",
            "additionalRequirements", "seed"
        }, "request")
        topic = _str(data.get("topicHint"), "topicHint", MAX_TOPIC_LENGTH)
        difficulty = _str(data.get("difficulty"), "difficulty", 16).upper()
        if difficulty not in ALLOWED_DIFFICULTIES:
            raise ValidationError("difficulty is invalid")
        languages = data.get("targetLanguages")
        if not isinstance(languages, list) or not languages:
            raise ValidationError("targetLanguages must be a non-empty array")
        if any(not isinstance(item, str) or not item.strip() for item in languages):
            raise ValidationError("targetLanguages must contain strings")
        normalized = tuple(dict.fromkeys(item.strip().upper() for item in languages))
        if any(item not in ALLOWED_LANGUAGES for item in normalized):
            raise ValidationError("targetLanguages contains an unsupported language")
        count = _int(data.get("testCaseCount"), "testCaseCount", 8, MAX_TEST_CASES)
        requirements = _str(data.get("additionalRequirements"), "additionalRequirements", MAX_REQUIREMENTS_LENGTH, False)
        seed = data.get("seed")
        if seed is not None:
            seed = _int(seed, "seed", -(2**63), 2**63 - 1)
        return cls(topic, difficulty, normalized, count, requirements, seed)


@dataclass(frozen=True)
class ProblemRepairRequest:
    request: ProblemGenerationRequest
    package: dict[str, Any]
    issues: tuple[str, ...]
    repair_guidance: str
    repair_targets: tuple[str, ...]
    solution_target: dict[str, str] | None = None

    @classmethod
    def from_json(cls, value: Any) -> "ProblemRepairRequest":
        root = _obj(value, {"request", "package", "feedback"}, "problem repair request")
        request = ProblemGenerationRequest.from_json({"request": root.get("request")})
        package = root.get("package")
        if not isinstance(package, dict):
            raise ValidationError("package must be an object")
        feedback = _obj(
            root.get("feedback"),
            {"issues", "repairGuidance", "repairTargets", "solutionTarget"},
            "deterministic feedback",
        )
        raw_issues = feedback.get("issues")
        if not isinstance(raw_issues, list) or not 1 <= len(raw_issues) <= MAX_REVIEW_ISSUES:
            raise ValidationError("deterministic feedback issues are invalid")
        issues = tuple(_str(item, "deterministic feedback issue", MAX_REVIEW_ISSUE) for item in raw_issues)
        guidance = _str(
            feedback.get("repairGuidance"),
            "deterministic feedback repairGuidance",
            MAX_REVIEW_GUIDANCE,
        )
        raw_targets = feedback.get("repairTargets")
        if not isinstance(raw_targets, list) or not 1 <= len(raw_targets) <= len(ALLOWED_REPAIR_TARGETS):
            raise ValidationError("deterministic feedback repairTargets are invalid")
        targets: list[str] = []
        for item in raw_targets:
            target = _str(item, "deterministic feedback repairTarget", 32).upper()
            if target not in ALLOWED_REPAIR_TARGETS:
                raise ValidationError("deterministic feedback repairTarget is invalid")
            if target not in targets:
                targets.append(target)
        focus = feedback.get("solutionTarget")
        if focus is not None:
            focus = _obj(focus, {"language", "role", "scope", "reason"}, "solutionTarget")
            if (targets != ["SOLUTIONS"] or focus.get("language") not in request.target_languages
                    or focus.get("role") not in ("PRIMARY", "INDEPENDENT")
                    or focus.get("scope") not in ("BUILD", "SAMPLE", "HIDDEN")
                    or focus.get("reason") not in ("TIME", "MEMORY", "OUTPUT", "RUNTIME", "MISMATCH", "COMPILE")
                    or (focus["scope"] == "BUILD") != (focus["reason"] == "COMPILE")):
                raise ValidationError("invalid solutionTarget")
        return cls(request, package, issues, guidance, tuple(targets), focus)


@dataclass(frozen=True)
class ProblemDraft:
    problem_key: str
    title: str
    statement_format: str
    statement_content: str
    description: str
    input_description: str
    output_description: str
    output_mode: str
    constraints: str
    sample_input: str
    sample_output: str
    samples: tuple[dict[str, str], ...]
    time_limit_ms: int
    memory_limit_mb: int
    input_spec: dict[str, Any]
    tags: tuple[str, ...]


@dataclass(frozen=True)
class SolutionPlan:
    algorithm: str
    proof: str
    complexity: str
    pitfalls: tuple[str, ...]


@dataclass(frozen=True)
class SolutionSource:
    language: str
    role: str
    source_code: str
    explanation: str


@dataclass(frozen=True)
class TestCase:
    category: str
    input_data: str
    rationale: str


@dataclass(frozen=True)
class ProblemPackage:
    problem: dict[str, Any]
    input_spec: dict[str, Any]
    solution_plan: dict[str, Any]
    correctness_evidence: list[dict[str, Any]]
    solutions: list[dict[str, Any]]
    test_cases: list[dict[str, Any]]


def validate_problem_draft(value: Any, *, inputs_only: bool = False) -> dict[str, Any]:
    root = _obj(value, {"problem", "inputSpec"}, "problem draft")
    problem = _obj(root.get("problem"), {
        "problemKey", "title", "statementFormat", "statementContent", "description",
        "inputDescription", "outputDescription", "outputMode", "constraints", "sampleInput", "sampleOutput",
        "samples", "timeLimitMs", "memoryLimitMb", "supportedLanguages", "difficulty", "tags"
    }, "problem")
    key = _str(problem.get("problemKey"), "problem.problemKey", 64)
    if PROBLEM_KEY_PATTERN.fullmatch(key) is None:
        raise ValidationError(
            f"problem.problemKey must match {PROBLEM_KEY_REGEX}"
        )
    title = _str(problem.get("title"), "problem.title", 255)
    statement_format = _str(problem.get("statementFormat"), "problem.statementFormat", 16).upper()
    if statement_format not in {"PLAIN", "MARKDOWN", "LATEX"}:
        raise ValidationError("problem.statementFormat is invalid")
    fields = {
        name: _str(problem.get(name), f"problem.{name}", MAX_SAMPLE_BYTES if name in {"sampleInput", "sampleOutput"} else MAX_STATEMENT_LENGTH, False)
        for name in ("statementContent", "description", "inputDescription", "outputDescription", "constraints", "sampleInput", "sampleOutput")
        if not inputs_only or name not in ("sampleInput", "sampleOutput")
    }
    output_mode = _str(problem.get("outputMode"), "problem.outputMode", 16).upper()
    if output_mode not in OUTPUT_MODES:
        raise ValidationError("problem.outputMode must be EXACT")
    _validate_exact_output_contract(fields["outputDescription"])
    raw_samples = problem.get("samples")
    if not isinstance(raw_samples, list) or not MIN_SAMPLES <= len(raw_samples) <= MAX_SAMPLES:
        raise ValidationError(f"problem.samples must contain between {MIN_SAMPLES} and {MAX_SAMPLES} entries")
    samples: list[dict[str, Any]] = []
    seen_samples: set[str] = set()
    for index, item in enumerate(raw_samples):
        sample = _obj(item, {"inputData", "outputData"}, f"problem.samples[{index}]")
        input_data = _str(sample.get("inputData"), f"problem.samples[{index}].inputData", MAX_SAMPLE_BYTES, False)
        # Older providers may still echo answers. Never propagate those to the draft or other roles.
        output_data = "" if inputs_only else _str(sample.get("outputData"), f"problem.samples[{index}].outputData", MAX_SAMPLE_BYTES)
        if len(input_data.encode("utf-8")) > MAX_SAMPLE_BYTES or len(output_data.encode("utf-8")) > MAX_SAMPLE_BYTES:
            raise ValidationError("problem sample is too large")
        canonical = canonical_input(input_data)
        if canonical in seen_samples:
            raise ValidationError("problem.samples contain duplicate inputs")
        seen_samples.add(canonical)
        samples.append({"inputData": input_data} if inputs_only else {"inputData": input_data, "outputData": output_data})
    if inputs_only:
        fields["sampleInput"] = samples[0]["inputData"]
    elif fields["sampleInput"] != samples[0]["inputData"] or fields["sampleOutput"] != samples[0]["outputData"]:
        raise ValidationError("legacy sampleInput/sampleOutput must match the first sample")
    time_limit = _int(problem.get("timeLimitMs"), "problem.timeLimitMs", 100, 60000)
    memory_limit = _int(problem.get("memoryLimitMb"), "problem.memoryLimitMb", 16, 2048)
    languages = problem.get("supportedLanguages")
    if not isinstance(languages, list) or not languages:
        raise ValidationError("problem.supportedLanguages must be a non-empty array")
    languages = list(dict.fromkeys(str(item).upper() for item in languages))
    if any(item not in ALLOWED_LANGUAGES for item in languages):
        raise ValidationError("problem.supportedLanguages contains an unsupported language")
    difficulty = _str(problem.get("difficulty"), "problem.difficulty", 16).upper()
    if difficulty not in ALLOWED_DIFFICULTIES:
        raise ValidationError("problem.difficulty is invalid")
    tags = problem.get("tags", [])
    if not isinstance(tags, list) or len(tags) > 32 or any(not isinstance(item, str) or not item.strip() or len(item) > 64 for item in tags):
        raise ValidationError("problem.tags is invalid")
    spec = validate_input_spec(root.get("inputSpec"))
    for index, sample in enumerate(samples):
        _require_input_spec_match(
            sample["inputData"],
            spec,
            f"problem.samples[{index}].inputData",
        )
    return {"problem": {"problemKey": key, "title": title, "statementFormat": statement_format,
                         **fields, "outputMode": output_mode, "samples": samples, "timeLimitMs": time_limit, "memoryLimitMb": memory_limit,
                         "supportedLanguages": languages, "difficulty": difficulty, "tags": tags},
            "inputSpec": spec}


def validate_validator_source(value: Any) -> dict[str, Any]:
    root = _obj(value, {"language", "sourceCode", "explanation"}, "validator")
    language = _str(root.get("language"), "validator.language", 16).upper()
    if language != "CPP17":
        raise ValidationError("validator must use CPP17")
    source = _str(root.get("sourceCode"), "validator.sourceCode", MAX_SOURCE_LENGTH)
    if len(source.encode()) > MAX_SOURCE_LENGTH:
        raise ValidationError("validator source exceeds byte budget")
    explanation = _str(root.get("explanation"), "validator.explanation", 5000)
    return {"language": language, "sourceCode": source, "explanation": explanation}


def validate_solution_plan(value: Any) -> dict[str, Any]:
    root = _obj(value, {"algorithm", "proof", "complexity", "pitfalls"}, "solution plan")
    pitfalls = root.get("pitfalls", [])
    if not isinstance(pitfalls, list) or len(pitfalls) > 32:
        raise ValidationError("solution plan pitfalls is invalid")
    return {"algorithm": _str(root.get("algorithm"), "algorithm", 10000),
            "proof": _str(root.get("proof"), "proof", 16000),
            "complexity": _str(root.get("complexity"), "complexity", 2000),
            "pitfalls": [_str(item, "pitfall", 500) for item in pitfalls]}


class MissingExecutableEvidence(ValidationError):
    pass


class MissingRepairInputSpec(ValidationError):
    pass


def validate_correctness_evidence(value: Any) -> dict[str, Any]:
    root = _obj(value, {"evidence"}, "correctness evidence")
    raw = root.get("evidence")
    if not isinstance(raw, list) or not 1 <= len(raw) <= MAX_EVIDENCE_ITEMS:
        raise ValidationError("correctness evidence must contain between 1 and 4 entries")
    result: list[dict[str, Any]] = []
    has_independent = False
    has_executable = False
    for index, item in enumerate(raw):
        obj = _obj(item, {"type", "summary", "scope", "independentFromSolutions", "executable", "limitations"}, f"evidence[{index}]")
        evidence_type = _str(obj.get("type"), "evidence.type", 32).upper()
        if evidence_type not in ALLOWED_EVIDENCE_TYPES:
            raise ValidationError("evidence.type is invalid")
        independent = obj.get("independentFromSolutions")
        executable = obj.get("executable")
        if not isinstance(independent, bool) or not isinstance(executable, bool):
            raise ValidationError("evidence independence flags must be boolean")
        limitations = obj.get("limitations", [])
        if not isinstance(limitations, list) or len(limitations) > 16:
            raise ValidationError("evidence limitations are invalid")
        item_result = {
            "type": evidence_type,
            "summary": _str(obj.get("summary"), "evidence.summary", MAX_EVIDENCE_TEXT),
            "scope": _str(obj.get("scope"), "evidence.scope", 4000),
            "independentFromSolutions": independent,
            "executable": executable,
            "limitations": [_str(text, "evidence.limitation", 500) for text in limitations],
        }
        result.append(item_result)
        has_independent = has_independent or independent
        has_executable = has_executable or executable
    if not has_independent:
        raise ValidationError("correctness evidence must be independent from generated solutions")
    if not has_executable:
        raise MissingExecutableEvidence("correctness evidence must include an executable or reproducible check")
    return {"evidence": result}


def validate_solution_sources(
    value: Any,
    languages: tuple[str, ...],
    required_role: str | None = None,
) -> dict[str, Any]:
    root = _obj(value, {"solutions"}, "solution sources")
    raw = root.get("solutions")
    expected_count = len(languages) if required_role else len(languages) * 2
    if not isinstance(raw, list) or len(raw) != expected_count:
        raise ValidationError(f"solutions must contain exactly {expected_count} entries")
    result: list[dict[str, Any]] = []
    seen_roles: set[tuple[str, str]] = set()
    source_by_language: dict[str, set[str]] = {}
    for index, item in enumerate(raw):
        obj = _obj(item, {"language", "role", "sourceCode", "explanation"}, f"solutions[{index}]")
        language = _str(obj.get("language"), "solution.language", 16).upper()
        if language not in languages:
            raise ValidationError("solution language is not requested")
        role = _str(obj.get("role"), "solution.role", 32).upper()
        if role not in {"PRIMARY", "INDEPENDENT"}:
            raise ValidationError("solution role is invalid")
        if required_role and role != required_role:
            raise ValidationError(f"solution role must be {required_role}")
        source = _str(obj.get("sourceCode"), "solution.sourceCode", MAX_SOURCE_LENGTH)
        if len(source.encode()) > MAX_SOURCE_LENGTH:
            raise ValidationError("solution source exceeds byte budget")
        explanation = _str(obj.get("explanation"), "solution.explanation", 5000)
        key = (language, role)
        if key in seen_roles:
            raise ValidationError("solution language/role contains duplicates")
        normalized_source = source.strip()
        if normalized_source in source_by_language.setdefault(language, set()):
            raise ValidationError("PRIMARY and INDEPENDENT source must be different")
        source_by_language[language].add(normalized_source)
        seen_roles.add(key)
        result.append({"language": language, "role": role, "sourceCode": source, "explanation": explanation})
    expected_roles = {(language, required_role) for language in languages} if required_role else {
        (language, role) for language in languages for role in ("PRIMARY", "INDEPENDENT")
    }
    if seen_roles != expected_roles:
        missing = sorted(expected_roles - seen_roles)
        raise ValidationError(f"solution matrix is incomplete: missing {missing}")
    return {"solutions": result}


def validate_test_cases(
    value: Any,
    requested_count: int,
    sample_inputs: tuple[str, ...] = (),
    input_spec: dict[str, Any] | None = None,
) -> dict[str, Any]:
    root = _obj(value, {"testCases"}, "test cases")
    raw = root.get("testCases")
    if not isinstance(raw, list) or len(raw) != requested_count:
        raise ValidationError("testCases count must exactly match requested count")
    result: list[dict[str, Any]] = []
    spec = validate_input_spec(input_spec) if input_spec is not None else None
    seen: set[str] = {canonical_input(item) for item in sample_inputs}
    for index, item in enumerate(raw):
        obj = _obj(item, {"category", "inputData", "rationale"}, f"testCases[{index}]")
        category = _str(obj.get("category"), "testCase.category", 32).upper()
        if category not in ALLOWED_CATEGORIES:
            raise ValidationError("testCase.category is invalid")
        input_data = _str(obj.get("inputData"), "testCase.inputData", MAX_TEST_INPUT_BYTES, False)
        if len(input_data.encode("utf-8")) > MAX_TEST_INPUT_BYTES:
            raise ValidationError("testCase.inputData is too large")
        if spec is not None:
            _require_input_spec_match(
                input_data,
                spec,
                f"testCases[{index}].inputData",
            )
        canonical = canonical_input(input_data)
        if canonical in seen:
            raise DuplicateTestInput("test cases contain input duplicates or sample duplicates")
        seen.add(canonical)
        rationale = _str(obj.get("rationale"), "testCase.rationale", 1000)
        result.append({"category": category, "inputData": input_data, "rationale": rationale})
    categories = {item["category"] for item in result}
    if len(categories) < 3:
        raise ValidationError("test cases must cover at least 3 categories")
    return {"testCases": result}


def validate_review(value: Any) -> dict[str, Any]:
    root = _obj(
        value,
        {"approved", "issues", "repairGuidance", "repairTargets"},
        "problem review",
    )
    approved = root.get("approved")
    if not isinstance(approved, bool):
        raise ValidationError("review.approved must be boolean")
    issues = root.get("issues", [])
    if not isinstance(issues, list) or len(issues) > MAX_REVIEW_ISSUES:
        raise ReviewError("REVIEW_INVALID", "review.issues is invalid")
    if any(isinstance(item, str) and len(item) > MAX_REVIEW_ISSUE for item in issues):
        raise ReviewError("REVIEW_ISSUE_TOO_LONG", "review.issue is too long")
    guidance = _str(root.get("repairGuidance"), "review.repairGuidance", MAX_REVIEW_GUIDANCE, False)

    raw_targets = root.get("repairTargets", [])
    if not isinstance(raw_targets, list) or len(raw_targets) > len(ALLOWED_REPAIR_TARGETS):
        raise ValidationError("review.repairTargets is invalid")
    targets: list[str] = []
    for item in raw_targets:
        target = _str(item, "review.repairTarget", 32).upper()
        if target not in ALLOWED_REPAIR_TARGETS:
            raise ValidationError("review.repairTarget is invalid")
        if target not in targets:
            targets.append(target)
    if approved and targets:
        raise ReviewError("REVIEW_CONFLICT", "approved review must not request repairs")
    if not approved and not targets:
        raise ReviewError("REVIEW_TARGETS_MISSING", "rejected review must identify at least one repair target")
    if approved and (issues or guidance.strip()) or not approved and (not issues or not guidance.strip()):
        raise ReviewError("REVIEW_CONFLICT", "review verdict conflicts with issues or guidance")
    if set(root) != {"approved", "issues", "repairGuidance", "repairTargets"} or not isinstance(root["repairGuidance"], str):
        raise ReviewError("REVIEW_INVALID", "review requires all fields")
    return {
        "approved": approved,
        "issues": [_str(item, "review.issue", MAX_REVIEW_ISSUE) for item in issues],
        "repairGuidance": guidance,
        "repairTargets": targets,
    }
