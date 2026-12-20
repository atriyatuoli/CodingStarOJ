"""Model-only line layout. The judge, checkpoints and public API still use InputSpec V2."""
import re

from .schemas import ValidationError, validate_input_spec


INSTRUCTIONS = (
    "Return inputSpec version 3. Each line has repeat, tokens and arrayLengthFrom. "
    "Each token has only type, min, max. Never label ordinary variables. "
    "Use null for arrayLengthFrom on all ordinary lines including repeated queries. "
    "For one fixed line containing an array, use ONE token rule and set arrayLengthFrom "
    "to the position of the integer length in an earlier fixed header, as 'line:column' (1-based). "
    "Example: header n q, then n values, then queries l r: the three lines have "
    "repeat '1','1','n' and arrayLengthFrom null,'1:1',null respectively. "
    "Use repeat 'n' for one or more lines, '*' for zero or more. Specify exact row counts "
    "and dependent bounds in semanticRules and enforce them in the validator. "
    "Only the initial fixed lines before any repeated line can use arrayLengthFrom. "
    "Every occurrence of a repeated line must have EXACTLY the declared number of tokens. "
    "Different operation types cannot have different widths in the same block. "
    "Design a uniform operation format, e.g. updates '1 l r x' and queries '2 p 0 0'. "
    "Define any reserved fields explicitly in the statement, token bounds and semanticRules, "
    "and use that format in every sample. Never rely on semanticRules to override line width. "
)


ROW_COUNTS = (
    " For rows counted by an earlier fixed header, set repeatCountFrom to the 1-based line:column "
    "of that integer, otherwise null. Example: header n m s t with 0 <= m, then m edge rows and a "
    "final vertex: repeatCountFrom is null, '1:2', null; repeat is '1', '*', '1'. "
    "Declare a nonnegative lower bound. Enforce the exact row count including zero in the validator."
)


class LayoutError(ValidationError):
    """A malformed array reference can be corrected without disclosing the response."""


def for_model(spec):
    """Translate an already validated spec for the statement editor or repair agent."""
    positions = {}
    lines = []
    for i, line in enumerate(spec["lines"], 1):
        tokens = []
        length = None
        for j, token in enumerate(line["tokens"], 1):
            if token.get("name"):
                positions[token["name"]] = f"{i}:{j}"
            if token.get("countRef"):
                length = positions[token["countRef"]]
            tokens.append({k: token.get(k) for k in ("type", "min", "max")})
        lines.append({**line, "tokens": tokens, "arrayLengthFrom": length})
    return {**spec, "version": 3, "lines": lines}


def _legacy(lines):
    # Some models used name as an ordinary column label on repeated rows.
    # Never discard a referenced name, array rule, bound or semantic constraint.
    refs = {t["countRef"] for line in lines for t in line["tokens"]
            if isinstance(t.get("countRef"), str)}
    for line in lines:
        if line.get("repeat") not in ("n", "*"):
            continue
        for token in line["tokens"]:
            name = token.get("name")
            if (isinstance(name, str) and re.fullmatch(r"[A-Za-z][A-Za-z0-9_]{0,31}", name)
                    and name not in refs and token.get("type") in ("INT", "LONG")
                    and token.get("countRef") is None):
                del token["name"]


def _header_token(lines, ref, i):
    if not isinstance(ref, str) or not re.fullmatch(r"[1-9][0-9]{0,2}:[1-9][0-9]{0,2}", ref):
        raise LayoutError("invalid header position")
    row, column = map(int, ref.split(":"))
    if (row >= i or any(r.get("repeat") != "1" for r in lines[:row])
            or column > len(lines[row - 1]["tokens"])):
        raise LayoutError("expected an earlier fixed header")
    header = lines[row - 1]["tokens"][column - 1]
    if header.get("type") not in ("INT", "LONG") or "countRef" in header:
        raise LayoutError("expected an integer scalar")
    return row, column, header


def _positional(lines):
    fixed = True
    for i, line in enumerate(lines, 1):
        fixed = fixed and line.get("repeat") == "1"
        if "arrayLengthFrom" not in line or any(set(t) != {"type", "min", "max"} for t in line["tokens"]):
            raise LayoutError("expected V3 line layout")
        ref = line.pop("arrayLengthFrom")
        count = line.pop("repeatCountFrom", None)
        if count is not None:
            if line.get("repeat") not in ("n", "*") or ref is not None:
                raise LayoutError("count reference requires a repeated row block")
            _, _, header = _header_token(lines, count, i)
            lower = header.get("min")
            if type(lower) is not int or lower < 0:
                raise LayoutError("row count requires a nonnegative lower bound")
            # V2 expresses minimum cardinality. The validator enforces the exact number.
            line["repeat"] = "*" if lower == 0 else "n"
        if ref is None:
            continue
        if not fixed or len(line["tokens"]) != 1:
            raise LayoutError("invalid array position")
        row, column, header = _header_token(lines, ref, i)
        header["name"] = f"len{row}_{column}"
        line["tokens"][0]["countRef"] = header["name"]


def from_model(raw):
    """Adapt only generated layout fields before the normal strict draft checks."""
    if not isinstance(raw, dict) or not isinstance(raw.get("inputSpec"), dict):
        return raw
    spec = raw["inputSpec"]
    version = spec.get("version")
    if type(version) is not int or version not in (2, 3):
        return raw
    rows = spec.get("lines")
    if not isinstance(rows, list) or any(
            not isinstance(line, dict) or not isinstance(line.get("tokens"), list)
            or any(not isinstance(t, dict) for t in line["tokens"]) for line in rows):
        raise LayoutError("invalid input lines")
    lines = [{**line, "tokens": [dict(t) for t in line["tokens"]]} for line in rows]
    if version == 3:
        _positional(lines)
    else:
        _legacy(lines)
    canonical = validate_input_spec({**spec, "version": 2, "lines": lines})
    return {**raw, "inputSpec": canonical}
