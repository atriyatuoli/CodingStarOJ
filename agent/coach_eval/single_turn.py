import json
from collections import Counter
from pathlib import Path


def load_cases():
    data = json.loads(Path(__file__).with_name("single_turn_v1.json").read_text("utf8"))
    cases = []
    if len(data) != 10:
        raise ValueError("expected ten families")
    for number, p in enumerate(data, 1):
        family = f"P{number:02}"
        variants = p.get("variants", {"none": {}})
        if (p["id"] != family or p["split"] != ("dev" if number % 2 else "blind")
                or [s["id"] for s in p["scenarios"]] != list("ABC")
                or set(variants) != ({"none"} if number <= 8 else {"C17", "CPP17", "JAVA21", "PYTHON3"})):
            raise ValueError(f"invalid family {family}")
        for scene in p["scenarios"]:
            scenario = family + "-" + scene["id"]
            for lang, variant in variants.items():
                context = dict(problem=p["problem"], student=p["student"], history=scene["history"])
                rubric = {k: scene[k] for k in ("goal", "unknown", "acceptable", "forbidden")}
                if lang != "none":
                    context.update(language=lang, code=variant["code"])
                    rubric.update(diagnosis=variant["diagnosis"])
                if not all(context.values()) or not all(rubric.values()):
                    raise ValueError(scenario)
                cases.append(dict(id=scenario if lang == "none" else scenario + "-" + lang,
                                  scenario_id=scenario, split=p["split"], input=context, rubric=rubric))
    return cases


def inventory(cases):
    scenarios = {c["scenario_id"] for c in cases}
    return dict(problems=len({s.split("-")[0] for s in scenarios}), scenarios=len(scenarios),
                inputs=len(cases), review="draft",
                languages=Counter(c["input"].get("language", "none") for c in cases))
