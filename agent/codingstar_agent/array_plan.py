"""Bounded arithmetic segments for two-line integer-array inputs. No model code runs here."""
from .problem_schemas import MAX_TEST_INPUT_BYTES, ValidationError


MAX_SEGMENTS = 12
MAX_ELEMENTS = 4096
MAX_PLAN_BYTES = 256 * 1024


def array_limit(spec: dict) -> int | None:
    lines = spec["lines"]
    if spec.get("version") != 2 or len(lines) != 2 or any(
            line["repeat"] != "1" or len(line["tokens"]) != 1 for line in lines):
        return None
    size, element = (line["tokens"][0] for line in lines)
    if (not size.get("name") or element.get("countRef") != size["name"]
            or element["type"] not in {"INT", "LONG"}):
        return None
    # Worst-case decimal width, a separator, and space for the length line.
    width = 12 if element["type"] == "INT" else 21
    byte_limit = min(MAX_TEST_INPUT_BYTES, spec.get("maxBytes") or MAX_TEST_INPUT_BYTES)
    limit = min(MAX_ELEMENTS, (byte_limit - 8) // width,
                (spec.get("maxTotalTokens") or MAX_ELEMENTS + 1) - 1,
                size["max"] if size.get("max") is not None else MAX_ELEMENTS)
    return limit if limit >= max(128, size.get("min") or 1) else None


def use_segments(cases: dict, limit: int, requested: int) -> None:
    """Customize a freshly built model schema, leaving the candidate protocol unchanged."""
    fields = {name: {"type": "integer"} for name in ("start", "step", "count")}
    fields["count"].update(minimum=1, maximum=limit)
    cases.update(minItems=requested, maxItems=requested)
    item = cases["items"]
    del item["properties"]["inputData"]
    item["properties"]["segments"] = {
        "type": "array", "minItems": 1, "maxItems": MAX_SEGMENTS,
        "items": {"type": "object", "additionalProperties": False,
                  "properties": fields, "required": list(fields)},
    }
    item["required"] = ["category", "segments", "rationale"]


def expand_cases(raw, limit: int, requested: int):
    if not isinstance(raw, list) or len(raw) != requested:
        raise ValidationError("wrong number of array cases")
    result = []
    total = 0
    for case in raw:
        if not isinstance(case, dict) or set(case) != {"segments", "category", "rationale"}:
            raise ValidationError("array case requires category, segments and rationale")
        parts = case["segments"]
        if not isinstance(parts, list) or not 1 <= len(parts) <= MAX_SEGMENTS:
            raise ValidationError("invalid segment count")
        values = []
        for part in parts:
            if (not isinstance(part, dict) or set(part) != {"start", "step", "count"}
                    or any(type(v) is not int or abs(v) > 2**64 - 1 for v in part.values())):
                raise ValidationError("invalid integer segment")
            count = part["count"]
            if not 1 <= count <= limit - len(values):
                raise ValidationError("array length exceeds the construction budget")
            values.extend(str(part["start"] + i * part["step"]) for i in range(count))
        text = str(len(values)) + "\n" + " ".join(values) + "\n"
        total += len(text)
        if total > MAX_PLAN_BYTES or len(text) > MAX_TEST_INPUT_BYTES:
            raise ValidationError("expanded array data exceeds byte budget")
        result.append({"category": case["category"], "inputData": text, "rationale": case["rationale"]})
    return result


def compact_case(case: dict) -> dict:
    """Losslessly encode regular arrays for review and repair, including after a restart."""
    text = case["inputData"]
    if len(text) < 256:
        return case
    try:
        header, line = text.splitlines()
        values = [int(word) for word in line.split()]
    except ValueError:
        return case
    if header != str(len(values)) or text != header + "\n" + " ".join(map(str, values)) + "\n":
        return case
    parts = []
    i = 0
    while i < len(values):
        start = values[i]
        step = values[i + 1] - start if i + 1 < len(values) else 0
        j = i + 1
        while j < len(values) and values[j] - values[j - 1] == step:
            j += 1
        parts.append({"start": start, "step": step, "count": j - i})
        if len(parts) > MAX_SEGMENTS * 2:
            return case
        i = j
    return {"category": case["category"], "segments": parts, "rationale": case["rationale"]}


SEGMENT_DESCRIPTION = (
    "For a test with segments, concatenate each segment's integers start + i * step "
    "for i from 0 through count-1 in order. The platform writes the total count n on line one "
    "and these n integers on line two. Check semantic constraints across segment boundaries. "
)


def instructions(limit: int, requested: int) -> str:
    return (SEGMENT_DESCRIPTION +
            f"Return exactly {requested} distinct test cases using segments only. Never list raw array elements. "
            f"Use 1 to {MAX_SEGMENTS} short segments per case. Sum of counts per case must be at most {limit}, "
            "even if the problem permits larger n. Use one large case within this cap and keep all other cases "
            "small where legal. For a single element use count=1 and step=0. Keep each rationale under 100 characters. "
            "For distinct mountain arrays, one possible construction uses ascending even values followed by "
            "descending odd values strictly below the peak. Respect the actual problem's bounds and semantics.")
