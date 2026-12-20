import argparse
import json

from .domain import RequestConflict, TransitionDenied
from .runtime import ProblemAgent


def main() -> int:
    parser = argparse.ArgumentParser(description="STD-first task runtime")
    commands = parser.add_subparsers(dest="command", required=True)
    create = commands.add_parser("create")
    create.add_argument("key")
    create.add_argument("requirement")
    timeline = commands.add_parser("timeline")
    timeline.add_argument("task_id")
    timeline.add_argument("--html", metavar="FILE")
    for name in ("show", "write", "verify", "explore", "pause", "resume", "cancel", "generate", "review"):
        commands.add_parser(name).add_argument("task_id")
    for name in ("approve", "return"):
        decision = commands.add_parser(name)
        decision.add_argument("task_id")
        decision.add_argument("version", type=int)
        if name == "return":
            decision.add_argument("reason")
    serve = commands.add_parser("serve")
    serve.add_argument("--port", type=int, default=8011)
    args = parser.parse_args()
    if args.command == "serve":
        import uvicorn
        uvicorn.run("problem_agent.api:create_app", factory=True, host="127.0.0.1",
                    port=args.port, access_log=False)
        return 0
    agent = ProblemAgent()
    try:
        if args.command == "create":
            result = agent.create(args.key, args.requirement)
        elif args.command == "timeline":
            result = agent.timeline(args.task_id)
            if args.html:
                from pathlib import Path
                from .report import render
                with Path(args.html).open("x", encoding="utf-8") as report:
                    report.write(render(result))
                result = {"file": args.html, "sequence": result["state"]["sequence"]}
        elif args.command == "write":
            result = agent.write_scripted(args.task_id)
        elif args.command == "verify":
            result = agent.check_verification_request(args.task_id)
        elif args.command in ("review", "approve", "return"):
            from .loop import AgentLoop
            runner = AgentLoop(agent)
            if args.command == "review":
                result = runner.review(args.task_id)
            else:
                result = runner.decide_review(args.task_id, args.version, args.command, getattr(args, "reason", ""))
        elif args.command in ("generate", "explore"):
            from .loop import configured_loop
            runner = configured_loop(agent)
            result = runner.generate(args.task_id) if args.command == "generate" else runner.run(args.task_id)
        elif args.command in {"pause", "resume", "cancel"}:
            from .loop import AgentLoop
            result = AgentLoop(agent).control(args.task_id, args.command)
        else:
            result = agent.show(args.task_id)
    except FileExistsError:
        result = {"error": "REPORT_ALREADY_EXISTS"}
    except RequestConflict:
        result = {"error": "REQUEST_CONFLICT"}
    except TransitionDenied as exc:
        result = {"error": "TRANSITION_DENIED", "state": exc.state}
    except KeyError:
        result = {"error": "TASK_NOT_FOUND"}
    except ValueError:
        result = {"error": "INVALID_REQUEST"}
    print(json.dumps(result))
    return 2 if "error" in result else 0


if __name__ == "__main__":
    raise SystemExit(main())
