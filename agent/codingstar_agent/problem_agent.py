"""Compatibility entry point for the original task replay CLI."""
from problem_agent.__main__ import main
from problem_agent.config import MYSQL_DIR, mysql_config
from problem_agent.domain import RequestConflict, TransitionDenied
from problem_agent.runtime import ProblemAgent

if __name__ == "__main__":
    raise SystemExit(main())
