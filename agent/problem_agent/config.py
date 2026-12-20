from dataclasses import dataclass, field
import os
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
MYSQL_DIR = ROOT / "deploy" / "mysql"
SERVICE_FILE = ROOT / "deploy" / "problem-agent" / ".env"


def read_env(path: Path) -> dict[str, str]:
    settings = {}
    if path.is_file():
        for line in path.read_text(encoding="utf-8-sig").splitlines():
            key, sep, value = line.partition("=")
            if sep and not key.strip().startswith("#"):
                settings[key.strip()] = value.strip().strip("\"'")
    return settings


def mysql_config():
    values = read_env(MYSQL_DIR / ".env")

    def setting(name, default=None):
        key = "PROBLEM_MYSQL_" + name
        return os.getenv(key, values.get(key, default))

    if not setting("HOST") or not setting("PASSWORD"):
        raise ValueError("Missing problem agent MySQL configuration")
    return dict(host=setting("HOST"), port=int(setting("PORT", "13306")),
                user="problem_agent", password=setting("PASSWORD"),
                database="problem_agent_test" if setting("TEST") == "1" else "problem_agent",
                charset="utf8mb4", connect_timeout=5, read_timeout=15, write_timeout=15,
                ssl_ca=setting("CA", str(MYSQL_DIR / "ca.pem")), ssl_verify_cert=True)


@dataclass(frozen=True)
class Settings:
    api_token: str = field(repr=False)
    redis_url: str = field(repr=False)
    milvus_uri: str
    milvus_token: str = field(repr=False)
    database: str = "problem_agent"
    collection: str = "knowledge_v1"
    namespace: str = "problem-agent:v1"

    @classmethod
    def load(cls):
        v = {**read_env(SERVICE_FILE), **os.environ}
        def required(key):
            value = v.get("PROBLEM_" + key, "").strip()
            if not value:
                raise ValueError("Missing PROBLEM_" + key)
            return value

        token = required("API_TOKEN")
        if not token.isascii() or len(token) < 32:
            raise ValueError("Invalid PROBLEM_API_TOKEN")
        milvus_token = required("MILVUS_TOKEN")
        if milvus_token.startswith("root:"):
            raise ValueError("Use a dedicated Milvus account")
        return cls(token, required("REDIS_URL"), required("MILVUS_URI").rstrip("/"),
                   milvus_token, namespace="problem-agent:test" if v.get("PROBLEM_MYSQL_TEST") == "1"
                   else "problem-agent:v1")
