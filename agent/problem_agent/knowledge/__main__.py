import argparse
import json
from dataclasses import asdict

from .evaluation import evaluate
from .index import build, SCOPES
from .retrieval import Retriever
from .provider import probe


def main():
    parser = argparse.ArgumentParser(description="Offline knowledge operations")
    commands = parser.add_subparsers(dest="command", required=True)
    index = commands.add_parser("index")
    index.add_argument("--dense", action="store_true")
    index.add_argument("--scope", choices=SCOPES)
    commands.add_parser("evaluate")
    commands.add_parser("probe")
    search = commands.add_parser("search")
    search.add_argument("query")
    search.add_argument("--scope", choices=SCOPES, default="methods")
    search.add_argument("--mode", choices=["bm25", "hybrid", "rerank"], default="rerank")
    args = parser.parse_args()
    if args.command == "index":
        build(args.dense, [args.scope] if args.scope else SCOPES)
    elif args.command == "evaluate":
        evaluate()
    elif args.command == "probe":
        print(json.dumps(probe(), indent=2))
    else:
        role = "explorer" if args.scope == "methods" else "reviewer"
        result = Retriever.configured().search(args.query, role=role, scope=args.scope, mode=args.mode)
        print(json.dumps(asdict(result), ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
