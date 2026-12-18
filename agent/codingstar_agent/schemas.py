from __future__ import annotations

from dataclasses import dataclass
import re
from typing import Any


ALLOWED_CATEGORIES = {
    "NORMAL",
    "BOUNDARY",
    "MINIMUM",
    "MAXIMUM",
    "ADVERSARIAL",
    "NO_SOLUTION",
    "RANDOM",
}
ALLOWED_STRATEGIES = {"BALANCED", "BOUNDARY", "RANDOM", "CUSTOM"}
ALLOWED_TOKEN_TYPES = {"INT", "LONG", "FLOAT", "STRING"}
ALLOWED_REVIEW_VIOLATIONS = {
    "ADDITIONAL_REQUIREMENT",
    "CATEGORY_MISMATCH",
    "COVERAGE_MISMATCH",
    "REDUNDANT_COVERAGE",
    "SEMANTIC_RULE",
    "STRUCTURE_INVALID",
}
SHA256_PATTERN = re.compile(r"^[0-9a-f]{64}$")
REASON_CODE_PATTERN = re.compile(r"^[A-Z][A-Z0-9_]{0,63}$")

# InputSpec is serialized into Java Integer/Long fields. Keep the Python
# boundary aligned with those types and cap nested collections before they
# can amplify validation or prompt size.
MAX_INPUT_SPEC_LINES = 64
MAX_INPUT_SPEC_TOKENS_PER_LINE = 64
MAX_INPUT_SPEC_TOTAL_TOKEN_RULES = 512
MAX_INPUT_SPEC_SEMANTIC_RULES = 64
MAX_INPUT_SPEC_ASSUMPTIONS = 64
MAX_INPUT_SPEC_STRING_LENGTH = 500
MAX_INPUT_SPEC_LONG = 2**63 - 1
MAX_INPUT_SPEC_INT = 2**31 - 1
MAX_COVERED_RISKS = 32
MAX_PLAN_GUIDANCE = 64


class ValidationError(ValueError):
    pass


def _strict_object(value: Any, fields: set[str], location: str) -> dict[str, Any]:
    if not isinstance(value, dict):
        raise ValidationError(f"{location} must be an object")
    unknown = set(value) - fields
    if unknown:
        raise ValidationError(f"{location} contains unknown fields: {sorted(unknown)}")
    return value


def _required_string(value: Any, field: str, max_length: int | None = None) -> str:
    if not isinstance(value, str) or not value.strip():
        raise ValidationError(f"{field} must be a non-empty string")
    if max_length is not None and len(value) > max_length:
        raise ValidationError(f"{field} is too long")
    return value


def _input_string(value: Any, field: str) -> str:
    if not isinstance(value, str):
        raise ValidationError(f"{field} must be a string")
    return value


def _bounded_string(value: Any, field: str, max_length: int) -> str:
    result = _input_string(value, field)
    if len(result) > max_length:
        raise ValidationError(f"{field} is too long")
    return result


def _optional_string(value: Any, field: str) -> str:
    if value is None:
        return ""
    if not isinstance(value, str):
        raise ValidationError(f"{field} must be a string")
    return value


def _optional_bounded_string(value: Any, field: str, max_length: int) -> str:
    result = _optional_string(value, field)
    if len(result) > max_length:
        raise ValidationError(f"{field} is too long")
    return result


def _optional_integer(value: Any, field: str) -> int | None:
    if value is None:
        return None
    if not isinstance(value, int) or isinstance(value, bool):
        raise ValidationError(f"{field} must be an integer")
    return value


def _optional_bounded_integer(
    value: Any,
    field: str,
    minimum: int,
    maximum: int,
) -> int | None:
    result = _optional_integer(value, field)
    if result is not None and not minimum <= result <= maximum:
        raise ValidationError(f"{field} must be between {minimum} and {maximum}")
    return result


@dataclass(frozen=True)
class Problem:
    problem_key: str
    title: str
    description: str
    input_description: str
    output_description: str
    constraints_text: str
    sample_input: str
    sample_output: str
    time_limit_ms: int | None
    memory_limit_mb: int | None


@dataclass(frozen=True)
class Generation:
    case_count: int
    strategy: str
    categories: tuple[str, ...]
    seed: int | None
    additional_requirements: str
    input_spec: dict[str, Any] | None


@dataclass(frozen=True)
class ExistingSummary:
    existing_count: int
    input_hashes: tuple[str, ...]
    category_counts: dict[str, int]


@dataclass(frozen=True)
class GenerateRequest:
    problem: Problem
    generation: Generation
    existing_summary: ExistingSummary

    @classmethod
    def from_json(cls, value: Any) -> "GenerateRequest":
        root = _strict_object(value, {"problem", "generation", "existingSummary"}, "request")
        problem = _parse_problem(root.get("problem"))
        generation_data = _strict_object(
            root.get("generation"),
            {
                "caseCount",
                "strategy",
                "categories",
                "seed",
                "additionalRequirements",
                "inputSpec",
            },
            "generation",
        )

        case_count = generation_data.get("caseCount")
        if not isinstance(case_count, int) or isinstance(case_count, bool) or not 1 <= case_count <= 20:
            raise ValidationError("caseCount must be an integer between 1 and 20")
        strategy = _required_string(generation_data.get("strategy"), "strategy").upper()
        if strategy not in ALLOWED_STRATEGIES:
            raise ValidationError("strategy is invalid")
        categories_value = generation_data.get("categories")
        if not isinstance(categories_value, list) or not categories_value:
            raise ValidationError("categories must be a non-empty array")
        categories: list[str] = []
        for category_value in categories_value:
            category = _required_string(category_value, "category").upper()
            if category not in ALLOWED_CATEGORIES:
                raise ValidationError(f"unsupported category: {category}")
            if category not in categories:
                categories.append(category)
        seed = _optional_integer(generation_data.get("seed"), "seed")
        input_spec = generation_data.get("inputSpec")
        if input_spec is not None:
            input_spec = validate_input_spec(input_spec)
        return cls(
            problem=problem,
            generation=Generation(
                case_count=case_count,
                strategy=strategy,
                categories=tuple(categories),
                seed=seed,
                additional_requirements=_optional_bounded_string(
                    generation_data.get("additionalRequirements"),
                    "additionalRequirements",
                    1000,
                ),
                input_spec=input_spec,
            ),
            existing_summary=_parse_existing_summary(root.get("existingSummary")),
        )


@dataclass(frozen=True)
class InputSpecExtractRequest:
    problem: Problem

    @classmethod
    def from_json(cls, value: Any) -> "InputSpecExtractRequest":
        root = _strict_object(value, {"problem"}, "request")
        return cls(_parse_problem(root.get("problem")))


def _parse_problem(value: Any) -> Problem:
    problem_data = _strict_object(
        value,
        {
            "problemKey",
            "title",
            "description",
            "inputDescription",
            "outputDescription",
            "constraintsText",
            "sampleInput",
            "sampleOutput",
            "timeLimitMs",
            "memoryLimitMb",
        },
        "problem",
    )
    return Problem(
        problem_key=_required_string(problem_data.get("problemKey"), "problemKey"),
        title=_required_string(problem_data.get("title"), "title"),
        description=_optional_string(problem_data.get("description"), "description"),
        input_description=_optional_string(problem_data.get("inputDescription"), "inputDescription"),
        output_description=_optional_string(problem_data.get("outputDescription"), "outputDescription"),
        constraints_text=_optional_string(problem_data.get("constraintsText"), "constraintsText"),
        sample_input=_optional_string(problem_data.get("sampleInput"), "sampleInput"),
        sample_output=_optional_string(problem_data.get("sampleOutput"), "sampleOutput"),
        time_limit_ms=_optional_integer(problem_data.get("timeLimitMs"), "timeLimitMs"),
        memory_limit_mb=_optional_integer(problem_data.get("memoryLimitMb"), "memoryLimitMb"),
    )


def _parse_existing_summary(value: Any) -> ExistingSummary:
    if value is None:
        return ExistingSummary(0, (), {})
    summary = _strict_object(
        value,
        {"existingCount", "inputHashes", "categoryCounts"},
        "existingSummary",
    )
    existing_count = summary.get("existingCount")
    if (
        not isinstance(existing_count, int)
        or isinstance(existing_count, bool)
        or existing_count < 0
    ):
        raise ValidationError("existingSummary.existingCount must be a non-negative integer")

    hashes_value = summary.get("inputHashes")
    if not isinstance(hashes_value, list):
        raise ValidationError("existingSummary.inputHashes must be an array")
    hashes: list[str] = []
    for index, raw_hash in enumerate(hashes_value):
        if not isinstance(raw_hash, str) or not SHA256_PATTERN.fullmatch(raw_hash):
            raise ValidationError(
                f"existingSummary.inputHashes[{index}] must be a SHA-256 hex string"
            )
        if raw_hash in hashes:
            raise ValidationError("existingSummary.inputHashes must not contain duplicates")
        hashes.append(raw_hash)
    if len(hashes) > existing_count:
        raise ValidationError("existingSummary.existingCount must cover all inputHashes")

    counts_value = _strict_object(
        summary.get("categoryCounts"),
        ALLOWED_CATEGORIES,
        "existingSummary.categoryCounts",
    )
    category_counts: dict[str, int] = {}
    for category, count in counts_value.items():
        if not isinstance(count, int) or isinstance(count, bool) or count < 0:
            raise ValidationError(
                f"existingSummary.categoryCounts.{category} must be a non-negative integer"
            )
        category_counts[category] = count
    if sum(category_counts.values()) > existing_count:
        raise ValidationError("existingSummary.categoryCounts exceeds existingCount")
    return ExistingSummary(existing_count, tuple(hashes), category_counts)


def validate_input_spec(value: Any) -> dict[str, Any]:
    root = _strict_object(
        value,
        {"lines", "maxTotalTokens", "maxBytes", "semanticRules", "version"},
        "inputSpec",
    )
    version = root.get("version", 1)
    if type(version) is not int or version not in (1, 2):
        raise ValidationError("unsupported inputSpec version")
    names: set[str] = set()
    fixed = True
    lines_value = root.get("lines")
    if not isinstance(lines_value, list):
        raise ValidationError("inputSpec.lines must be an array")
    if len(lines_value) > MAX_INPUT_SPEC_LINES:
        raise ValidationError(
            f"inputSpec.lines must contain at most {MAX_INPUT_SPEC_LINES} items"
        )
    lines: list[dict[str, Any]] = []
    total_token_rules = 0
    for index, raw_line in enumerate(lines_value):
        line = _strict_object(raw_line, {"repeat", "tokens"}, f"inputSpec.lines[{index}]")
        repeat = _required_string(line.get("repeat"), f"inputSpec.lines[{index}].repeat")
        if repeat not in {"1", "n", "*"}:
            raise ValidationError(f"inputSpec.lines[{index}].repeat is invalid")
        tokens_value = line.get("tokens")
        if not isinstance(tokens_value, list):
            raise ValidationError(f"inputSpec.lines[{index}].tokens must be an array")
        if len(tokens_value) > MAX_INPUT_SPEC_TOKENS_PER_LINE:
            raise ValidationError(
                f"inputSpec.lines[{index}].tokens must contain at most "
                f"{MAX_INPUT_SPEC_TOKENS_PER_LINE} items"
            )
        total_token_rules += len(tokens_value)
        if total_token_rules > MAX_INPUT_SPEC_TOTAL_TOKEN_RULES:
            raise ValidationError(
                "inputSpec contains too many token rules"
            )
        tokens: list[dict[str, Any]] = []
        fixed = fixed and repeat == "1"
        declared: set[str] = set()
        for token_index, raw_token in enumerate(tokens_value):
            token = _strict_object(
                raw_token,
                {"type", "min", "max", "name", "countRef"} if version == 2 else {"type", "min", "max"},
                f"inputSpec.lines[{index}].tokens[{token_index}]",
            )
            token_type = _required_string(
                token.get("type"),
                f"inputSpec.lines[{index}].tokens[{token_index}].type",
            ).upper()
            if token_type not in ALLOWED_TOKEN_TYPES:
                raise ValidationError(f"unsupported token type: {token_type}")
            minimum = _optional_bounded_integer(
                token.get("min"),
                "token.min",
                -MAX_INPUT_SPEC_LONG - 1,
                MAX_INPUT_SPEC_LONG,
            )
            maximum = _optional_bounded_integer(
                token.get("max"),
                "token.max",
                -MAX_INPUT_SPEC_LONG - 1,
                MAX_INPUT_SPEC_LONG,
            )
            if minimum is not None and maximum is not None and minimum > maximum:
                raise ValidationError("token minimum exceeds maximum")
            tokens.append({"type": token_type, "min": minimum, "max": maximum})
            name, ref = token.get("name"), token.get("countRef")
            if name is not None:
                if (not fixed or not isinstance(name, str) or not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]{0,31}", name)
                        or name in names or name in declared or token_type not in {"INT", "LONG"}):
                    raise ValidationError("invalid inputSpec integer binding")
                declared.add(name)
                tokens[-1]["name"] = name
            if ref is not None:
                if (not fixed or len(tokens_value) != 1 or name is not None
                        or not isinstance(ref, str) or ref not in names):
                    raise ValidationError("invalid inputSpec countRef")
                tokens[-1]["countRef"] = ref
        names.update(declared)
        lines.append({"repeat": repeat, "tokens": tokens})
    max_total_tokens = _optional_bounded_integer(
        root.get("maxTotalTokens"),
        "maxTotalTokens",
        0,
        MAX_INPUT_SPEC_INT,
    )
    max_bytes = _optional_bounded_integer(
        root.get("maxBytes"),
        "maxBytes",
        0,
        MAX_INPUT_SPEC_INT,
    )
    semantic_rules_value = root.get("semanticRules", [])
    if not isinstance(semantic_rules_value, list):
        raise ValidationError("semanticRules must be an array")
    if len(semantic_rules_value) > MAX_INPUT_SPEC_SEMANTIC_RULES:
        raise ValidationError(
            "semanticRules must contain at most "
            f"{MAX_INPUT_SPEC_SEMANTIC_RULES} items"
        )
    semantic_rules = [
        _required_string(item, "semanticRules item", MAX_INPUT_SPEC_STRING_LENGTH)
        for item in semantic_rules_value
    ]
    return {
        **({"version": 2} if version == 2 else {}),
        "lines": lines,
        "maxTotalTokens": max_total_tokens,
        "maxBytes": max_bytes,
        "semanticRules": semantic_rules,
    }


def validate_generated_result(
    value: Any,
    requested_count: int,
    allowed_categories: tuple[str, ...] | None = None,
) -> dict[str, Any]:
    return _validate_candidate_result(
        value,
        requested_count,
        "model response",
        allowed_categories,
    )


def validate_repair_result(
    value: Any,
    requested_count: int,
    allowed_categories: tuple[str, ...] | None = None,
) -> dict[str, Any]:
    return _validate_candidate_result(
        value,
        requested_count,
        "repair response",
        allowed_categories,
    )


def _validate_candidate_result(
    value: Any,
    requested_count: int,
    location: str,
    allowed_categories: tuple[str, ...] | None,
) -> dict[str, Any]:
    root = _strict_object(value, {"testCases"}, location)
    test_cases = root.get("testCases")
    if not isinstance(test_cases, list) or not test_cases:
        raise ValidationError("testCases must be a non-empty array")
    if len(test_cases) > requested_count:
        raise ValidationError("model returned more test cases than requested")

    validated: list[dict[str, Any]] = []
    for index, raw_item in enumerate(test_cases):
        item = _strict_object(
            raw_item,
            {"category", "inputData", "explanation", "coveredRisks"},
            f"testCases[{index}]",
        )
        category = _required_string(item.get("category"), "category").upper()
        if category not in ALLOWED_CATEGORIES:
            raise ValidationError(f"unsupported category: {category}")
        if allowed_categories is not None and category not in allowed_categories:
            raise ValidationError(f"category was not requested: {category}")
        risks_value = item.get("coveredRisks")
        if not isinstance(risks_value, list):
            raise ValidationError("coveredRisks must be an array")
        if len(risks_value) > MAX_COVERED_RISKS:
            raise ValidationError(
                f"coveredRisks must contain at most {MAX_COVERED_RISKS} items"
            )
        risks = [
            _required_string(risk, "coveredRisks item", 100)
            for risk in risks_value
        ]
        validated.append(
            {
                "category": category,
                "inputData": _input_string(item.get("inputData"), "inputData"),
                "explanation": _required_string(item.get("explanation"), "explanation", 2000),
                "coveredRisks": risks,
            }
        )
    return {"testCases": validated}


def validate_plan_result(
    value: Any,
    requested_count: int,
    requested_categories: tuple[str, ...],
) -> dict[str, Any]:
    root = _strict_object(value, {"targets", "globalGuidance"}, "planner response")
    targets_value = root.get("targets")
    if not isinstance(targets_value, list) or not targets_value:
        raise ValidationError("planner targets must be a non-empty array")
    if len(targets_value) > len(requested_categories):
        raise ValidationError("planner returned too many category targets")

    targets: list[dict[str, Any]] = []
    seen_categories: set[str] = set()
    total = 0
    for index, raw_target in enumerate(targets_value):
        target = _strict_object(
            raw_target,
            {"category", "count", "focus", "coveredRisks"},
            f"planner targets[{index}]",
        )
        category = _required_string(target.get("category"), "planner category").upper()
        if category not in requested_categories:
            raise ValidationError(f"planner category was not requested: {category}")
        if category in seen_categories:
            raise ValidationError(f"planner category is duplicated: {category}")
        count = target.get("count")
        if not isinstance(count, int) or isinstance(count, bool) or count < 1:
            raise ValidationError("planner target count must be a positive integer")
        risks_value = target.get("coveredRisks")
        if not isinstance(risks_value, list):
            raise ValidationError("planner coveredRisks must be an array")
        if len(risks_value) > MAX_COVERED_RISKS:
            raise ValidationError(
                f"planner coveredRisks must contain at most {MAX_COVERED_RISKS} items"
            )
        risks = [
            _required_string(item, "planner coveredRisks item", 100)
            for item in risks_value
        ]
        targets.append(
            {
                "category": category,
                "count": count,
                "focus": _required_string(target.get("focus"), "planner focus", 1000),
                "coveredRisks": risks,
            }
        )
        seen_categories.add(category)
        total += count
    if total != requested_count:
        raise ValidationError(
            f"planner target counts must sum to requested count {requested_count}"
        )

    guidance_value = root.get("globalGuidance")
    if not isinstance(guidance_value, list):
        raise ValidationError("planner globalGuidance must be an array")
    if len(guidance_value) > MAX_PLAN_GUIDANCE:
        raise ValidationError(
            f"planner globalGuidance must contain at most {MAX_PLAN_GUIDANCE} items"
        )
    guidance = [
        _required_string(item, "planner globalGuidance item", 500)
        for item in guidance_value
    ]
    return {"targets": targets, "globalGuidance": guidance}


def validate_review_result(value: Any, expected_count: int) -> dict[str, Any]:
    root = _strict_object(value, {"results"}, "reviewer response")
    results_value = root.get("results")
    if not isinstance(results_value, list):
        raise ValidationError("reviewer results must be an array")

    results: list[dict[str, Any]] = []
    seen_indices: set[int] = set()
    for position, raw_result in enumerate(results_value):
        result = _strict_object(
            raw_result,
            {"index", "valid", "violations", "reason"},
            f"reviewer results[{position}]",
        )
        index = result.get("index")
        if not isinstance(index, int) or isinstance(index, bool):
            raise ValidationError("reviewer index must be an integer")
        if index < 0 or index >= expected_count or index in seen_indices:
            raise ValidationError("reviewer index mapping is invalid")
        valid = result.get("valid")
        if not isinstance(valid, bool):
            raise ValidationError("reviewer valid must be a boolean")
        violations_value = result.get("violations")
        if not isinstance(violations_value, list):
            raise ValidationError("reviewer violations must be an array")
        violations = [
            _required_string(item, "reviewer violation", 100)
            for item in violations_value
        ]
        if len(violations) > 10 or len(set(violations)) != len(violations):
            raise ValidationError("reviewer violations must be unique and limited to 10 codes")
        if any(not REASON_CODE_PATTERN.fullmatch(item) for item in violations):
            raise ValidationError("reviewer violations must contain machine-readable reason codes")
        if any(item not in ALLOWED_REVIEW_VIOLATIONS for item in violations):
            raise ValidationError("reviewer violations contain an unsupported reason code")
        reason = _bounded_string(result.get("reason"), "reviewer reason", 1000)
        if valid and (violations or reason):
            raise ValidationError("valid reviewer results must not contain rejection details")
        if not valid and (not violations or not reason.strip()):
            raise ValidationError("invalid reviewer results require violations and a reason")
        seen_indices.add(index)
        results.append(
            {
                "index": index,
                "valid": valid,
                "violations": violations,
                "reason": reason,
            }
        )

    if seen_indices != set(range(expected_count)):
        raise ValidationError("reviewer index mapping is incomplete")
    results.sort(key=lambda item: item["index"])
    return {"results": results}



_LEGACY_INPUT_SPEC_FIELDS = frozenset({"maxBytes", "maxTotalTokens", "semanticRules"})
_LEGACY_NEUTRAL_REVIEW_VALUES = frozenset({
    "",
    "none",
    "n/a",
    "n a",
    "na",
    "null",
    "valid",
    "pass",
    "passed",
    "ok",
    "approved",
    "no issue",
    "no issues",
    "no violation",
    "no violations",
    "no issues found",
    "no violations found",
})


# Positive explanations are optional metadata in the legacy reviewer contract.
# Some providers fill the ``reason`` field even when ``valid`` is true. Only
# discard text that is unmistakably affirmative; ambiguous or negative text is
# retained so the strict validator still fails closed.
_LEGACY_REVIEW_NEGATIVE_PATTERN = re.compile(
    r"(?:\b(?:invalid|incorrect|wrong|fail(?:s|ed|ure)?|violation|violat(?:e|es|ed)|"
    r"break(?:s|ing)?|problematic|mismatch|missing|duplicate|error|reject(?:ed|ion)|"
    r"issue|concern|unsafe|contradict(?:s|ory)?|out[- ]of[- ]range)\b|"
    r"\b(?:does|do|did)\s+not\b|\b(?:cannot|can't|doesn't|don't|didn't)\b|"
    r"\bnot\s+(?:valid|correct|satisf(?:y|ies|ied)|meet(?:s)?|within)\b|"
    r"\b(?:but|however)\b|(?:无效|错误|不正确|失败|违反|不满足|不符合|超出|缺少|重复|异常|拒绝|问题|风险))",
    re.IGNORECASE | re.UNICODE,
)
_LEGACY_REVIEW_POSITIVE_PATTERN = re.compile(
    r"^\s*(?:(?:the\s+)?(?:candidate|input|case)\s+(?:is\s+)?"
    r"(?:valid|accepted|correct|compliant|appropriate|within)|"
    r"(?:valid|accepted|correct|pass(?:es|ed)?|satisf(?:y|ies|ied)|"
    r"meet(?:s)?|within|appropriate|ordinary|normal|boundary|candidate(?:\s+is)?|"
    r"input(?:\s+is)?|no\s+(?:issue|violation)|有效|正确|通过|满足|符合|合法|正常|边界))",
    re.IGNORECASE | re.UNICODE,
)


def _is_affirmative_review_explanation(value: str) -> bool:
    text = value.strip()
    if not text or _LEGACY_REVIEW_NEGATIVE_PATTERN.search(text):
        return False
    return bool(_LEGACY_REVIEW_POSITIVE_PATTERN.search(text))


def normalize_legacy_input_spec_result(value: Any) -> Any:
    """Normalize the old extractor shape without weakening strict validation.

    A few OpenAI-compatible gateways/models place the three scalar/rule fields
    beside ``inputSpec`` even though the legacy contract nests them under it.
    Only that documented field allowlist is moved. Unknown fields remain in the
    result and are rejected by :func:`validate_input_spec_result`; a conflicting
    nested value is rejected here rather than guessed.
    """
    if not isinstance(value, dict):
        return value
    present = _LEGACY_INPUT_SPEC_FIELDS.intersection(value)
    if not present:
        return value
    input_spec = value.get("inputSpec")
    if not isinstance(input_spec, dict):
        raise ValidationError("legacy inputSpec response inputSpec must be an object")

    normalized = dict(value)
    nested = dict(input_spec)
    for field in _LEGACY_INPUT_SPEC_FIELDS:
        if field not in value:
            continue
        root_value = value[field]
        if field in input_spec and input_spec[field] != root_value:
            raise ValidationError(f"legacy inputSpec field {field} conflicts with nested inputSpec")
        if field not in input_spec:
            nested[field] = root_value
        normalized.pop(field, None)
    normalized["inputSpec"] = nested
    return normalized


def _is_neutral_review_value(value: str) -> bool:
    normalized = re.sub(r"[\s._/-]+", " ", value.strip().casefold()).strip()
    return normalized in _LEGACY_NEUTRAL_REVIEW_VALUES


def normalize_legacy_review_result(value: Any) -> Any:
    """Canonicalize narrowly compatible details from a valid legacy result.

    Older models sometimes emit values such as ``reason="passed"``, a positive
    explanation, or ``violations=["N/A"]`` together with ``valid=true``. Only
    neutral or unmistakably affirmative details are discarded. Real, negative,
    or ambiguous prose and all non-neutral violation codes are preserved so the
    strict reviewer validator still fails closed. Invalid results are not
    normalized.
    """
    if not isinstance(value, dict) or not isinstance(value.get("results"), list):
        return value

    normalized = dict(value)
    results: list[Any] = []
    for raw_result in value["results"]:
        if not isinstance(raw_result, dict) or raw_result.get("valid") is not True:
            results.append(raw_result)
            continue
        result = dict(raw_result)
        violations = result.get("violations")
        if violations is None:
            result["violations"] = []
        elif isinstance(violations, list):
            result["violations"] = [
                item
                for item in violations
                if not isinstance(item, str)
                or not (_is_neutral_review_value(item) or _is_affirmative_review_explanation(item))
            ]
        reason = result.get("reason")
        if reason is None or (isinstance(reason, str) and (
            _is_neutral_review_value(reason) or _is_affirmative_review_explanation(reason)
        )):
            result["reason"] = ""
        results.append(result)
    normalized["results"] = results
    return normalized


def validate_input_spec_result(value: Any) -> dict[str, Any]:
    root = _strict_object(value, {"inputSpec", "assumptions"}, "model response")
    assumptions_value = root.get("assumptions", [])
    if not isinstance(assumptions_value, list):
        raise ValidationError("assumptions must be an array")
    if len(assumptions_value) > MAX_INPUT_SPEC_ASSUMPTIONS:
        raise ValidationError(
            "assumptions must contain at most "
            f"{MAX_INPUT_SPEC_ASSUMPTIONS} items"
        )
    assumptions = [
        _required_string(item, "assumptions item", MAX_INPUT_SPEC_STRING_LENGTH)
        for item in assumptions_value
    ]
    return {"inputSpec": validate_input_spec(root.get("inputSpec")), "assumptions": assumptions}
