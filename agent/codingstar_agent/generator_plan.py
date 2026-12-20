"""Describe a sandboxed C++17 generator. Agent never compiles or executes source."""
from .problem_schemas import ALLOWED_CATEGORIES, MAX_SOURCE_LENGTH, ValidationError


def required(spec):
    return ((spec.get("maxBytes") or 0) > 65536 or (spec.get("maxTotalTokens") or 0) > 4096
            or any(t.get("name") and (t.get("max") or 0) > 4096
                   for line in spec["lines"] for t in line["tokens"]))


def array_bounds(spec):
    lines = spec["lines"]
    if len(lines) != 2 or any(line["repeat"] != "1" or len(line["tokens"]) != 1 for line in lines):
        return None
    head, element = (line["tokens"][0] for line in lines)
    if not head.get("name") or element.get("countRef") != head["name"] or element["type"] not in ("INT", "LONG"):
        return None
    width = 12 if element["type"] == "INT" else 21
    minimum = max(0, head.get("min") if head.get("min") is not None else 1)
    maximum = min(head.get("max") if head.get("max") is not None else 1000000,
                  (spec.get("maxTotalTokens") or 1000001) - 1,
                  (min(16777216, spec.get("maxBytes") or 16777216) - 32) // width, 1000000)
    if maximum < minimum:
        raise ValidationError("array cannot fit the generator size budget")
    return minimum, maximum


def schema(count):
    case = {"category": {"type": "string", "enum": sorted(ALLOWED_CATEGORIES)},
            "size": {"type": "integer", "minimum": 0, "maximum": 1000000},
            "rationale": {"type": "string"}}
    fields = {"language": {"type": "string", "enum": ["CPP17"]}, "sourceCode": {"type": "string"},
              "cases": {"type": "array", "minItems": count, "maxItems": count,
                        "items": {"type": "object", "properties": case, "required": list(case),
                                  "additionalProperties": False}}}
    return {"type": "object", "properties": fields, "required": list(fields), "additionalProperties": False}


def validate(raw, count, spec):
    if not isinstance(raw, dict) or set(raw) != {"testCases"}:
        raise ValidationError("generator plan requires testCases")
    plan = raw["testCases"]
    if not isinstance(plan, dict) or set(plan) != {"language", "sourceCode", "cases"} or plan["language"] != "CPP17":
        raise ValidationError("invalid generator contract")
    source, cases = plan["sourceCode"], plan["cases"]
    if not isinstance(source, str) or not source.strip() or len(source.encode()) > MAX_SOURCE_LENGTH:
        raise ValidationError("invalid generator source")
    if not isinstance(cases, list) or len(cases) != count:
        raise ValidationError("invalid generator case count")
    bounds = array_bounds(spec)
    low, high = bounds or (0, 1000000)
    for item in cases:
        if (not isinstance(item, dict) or set(item) != {"category", "size", "rationale"}
                or type(item["size"]) is not int or not low <= item["size"] <= high
                or not isinstance(item["category"], str) or item["category"] not in ALLOWED_CATEGORIES
                or not isinstance(item["rationale"], str) or not 1 <= len(item["rationale"].strip()) <= 1000):
            raise ValidationError("invalid generator parameter")
    if len({item["category"] for item in cases}) < 3:
        raise ValidationError("at least three generator categories required")
    if bounds and not {low, high}.issubset({item["size"] for item in cases}):
        raise ValidationError("missing array size boundaries")
    return raw


CALLER_CONTRACT = (
    "The platform invokes the generator separately for each descriptor. For 1-based index i, "
    "stdin is (seed, i, total, cases[i-1].size). The caller supplies size. Reading it from stdin "
    "is required; never hard-code sizes into a second index table. Only the platform can rescale "
    "a duplicate within the permitted array bounds. "
)


def review_instructions(plan, spec, checks):
    text = CALLER_CONTRACT
    if checks.get("rescaled") is False:
        text += f"No size was adjusted. Executed descriptor indices: 1..{len(plan['cases'])} at the listed sizes. "
        if array_bounds(spec):
            text += "The harness verified output n against every descriptor size. "
    elif checks.get("rescaled") is True:
        text += "A duplicate was rescaled. Do not assume every original descriptor size ran unchanged. "
    sizes = ", ".join(f"{i}={case['size']}" for i, case in enumerate(plan["cases"], 1))
    return (text + "Planned index=size pairs: " + sizes + ". "
            "Trace the actual output transformation before judging a coverage claim. Distinguish rotation "
            "direction from the position of the minimum. For a mismatch identify the descriptor index, "
            "the exact expression and the resulting discrepancy. Never hypothesize different caller inputs. "
            "For operation sequences, count loop iterations and trace the first cycle and tail. "
            "An alternating sequence may start with either operation unless a starting order is specified. "
            "A padding branch is a defect only if reachable and harmful under the caller contract. "
            "For example, q=1 cannot cover two operation types; q=6 with updates on even zero-based "
            "indices and queries on odd indices is a valid alternation. "
            "A preference for a different legal random distribution alone is not a blocking defect. "
            "Do not return source code.")


def instructions(spec, count):
    bounds = array_bounds(spec)
    return (
        "testCases is a C++17 input generator plan. Provide one complete deterministic CPP17 program "
        f"and exactly {count} case descriptors covering at least three categories, including special structures. "
        "Read four integers from stdin: signed 64-bit seed, 1-based index, "
        "total case count, size. Print exactly one legal problem INPUT to stdout. No answers, labels or "
        "file access. Use index and seed to avoid duplicates and sample collisions. Never use time or entropy. "
        "Compare small fixed inputs with every public sample, including the last line. "
        "If identical, change a legal value or use a different construction. A new seed cannot change "
        "a hard-coded input. For zero-count blocks emit no rows and still print all trailing fields. "
        "Check the actual printed inputs, not just different case labels or internal parameters. "
        "Verify each rationale against the final printed order. State actual operation counts after scaling and the first operation when "
        "claiming alternation. Never claim both operations when only one is emitted. Avoid redundant padding. "
        "For rotations, output[i]=sorted[(i+k)%n] "
        "puts the minimum at zero-based position (n-k)%n, not k. State the direction explicitly. "
        "Use distinct small sizes whenever possible. If only one valid input exists at the minimum, "
        "use that size exactly once. Honor the size argument so duplicate cases can be rescaled. "
        "Respect semantic rules and numeric bounds. At most 16 MiB per input, 256 MiB per problem including outputs. "
        "Do not enumerate data in the source. Do not include raw test inputs. "
        + CALLER_CONTRACT
        + (f"Each size is the actual n. Include both n={bounds[0]} and n={bounds[1]}, keep all sizes in this range."
           if bounds else "Use size as a deterministic scale parameter from 0 to 1000000.")
    )
