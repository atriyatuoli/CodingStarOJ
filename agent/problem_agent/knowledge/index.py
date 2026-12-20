"""Offline, versioned import. Only this command needs a Milvus writer."""
from dataclasses import asdict
from hashlib import sha256
import json
from time import sleep

from .cards import METHODS
from .provider import DIM, EMBED, INDEX_KEYS, configured_provider
from ..config import ROOT, Settings, read_env
from ..infrastructure.milvus import Milvus
from ..infrastructure.mysql import TaskStore

DATA = ROOT / "data" / "open-r1" / "m3"
SCOPES = ("methods", "corpus")


def documents():
    stats = json.loads((DATA / "stats.json").read_text())
    raw = (DATA / "problems.jsonl").read_bytes()
    if sha256(raw).hexdigest() != stats["files"]["problems.jsonl"] or stats["held_out_overlap"]:
        raise ValueError("Invalid corpus or held-out overlap")
    rows = [json.loads(line) for line in raw.splitlines()]
    corpus = {r["id"]: r for r in rows}
    if len(corpus) != stats["kept"] or not all(800 <= r["rating"] < 2000 for r in rows):
        raise ValueError("Unexpected question IDs or ratings")
    methods = {}
    for key, card in METHODS.items():
        if not set(card.source_ids.split()) <= corpus.keys():
            raise ValueError(f"Unknown source for {key}")
        methods[key] = dict(asdict(card), revision=stats["revision"], source="open-r1/codeforces",
                            license="CC-BY-4.0", origin="curated")
    return {"methods": methods, "corpus": corpus}


def texts(scope, docs):
    if scope == "methods":
        return {key: METHODS[key].text() for key in docs}
    return {key: (r["title"] + "\n" + r["description"] + "\n" + r["input_format"]
                  + "\n" + r["output_format"]).encode()[:7800].decode(errors="ignore")
            for key, r in docs.items()}


def collection(scope, dense, model=EMBED):
    if scope not in SCOPES:
        raise ValueError("Unknown retrieval scope")
    return f"m3_{scope}_{INDEX_KEYS[model] if dense else 'bm25'}_v1"


def persist(store, data):
    with store.transaction() as cur:
        cur.execute("""CREATE TABLE IF NOT EXISTS knowledge_documents (
            scope VARCHAR(16) NOT NULL, doc_id VARCHAR(128) NOT NULL, body JSON NOT NULL,
            PRIMARY KEY(scope, doc_id)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin""")
        for scope, docs in data.items():
            cur.executemany("""INSERT INTO knowledge_documents(scope,doc_id,body)
                VALUES (%s,%s,%s) AS new ON DUPLICATE KEY UPDATE body=new.body""",
                [(scope, key, json.dumps(doc, ensure_ascii=False)) for key, doc in docs.items()])


def prepare(admin, target, dense):
    field = "dense" if dense else "sparse"
    if not admin.call("collections/has", **target)["has"]:
        schema = {"autoId": False, "enabledDynamicField": False, "fields": [
            {"fieldName": "id", "dataType": "VarChar", "isPrimary": True,
             "elementTypeParams": {"max_length": "128"}},
            {"fieldName": "text", "dataType": "VarChar",
             "elementTypeParams": {"max_length": "8192", "enable_analyzer": True,
                                   "analyzer_params": {"type": "chinese"}}},
            ({"fieldName": field, "dataType": "FloatVector", "elementTypeParams": {"dim": str(DIM)}}
             if dense else {"fieldName": field, "dataType": "SparseFloatVector"})]}
        if not dense:
            schema["functions"] = [{"name": "bm25", "type": "BM25", "inputFieldNames": ["text"],
                                    "outputFieldNames": [field], "params": {}}]
        admin.call("collections/create", **target, schema=schema)
    if not admin.call("indexes/list", **target):
        admin.call("indexes/create", **target, indexParams=[{
            "fieldName": field, "indexName": field + "_index",
            "indexType": "FLAT" if dense else "SPARSE_INVERTED_INDEX",
            "metricType": "COSINE" if dense else "BM25", "params": {}}])
    admin.call("collections/load", **target)
    admin.call("roles/grant_privilege_v2", roleName="problem_agent_read",
               privilege="CollectionReadOnly", **target)


def vectors(provider, items, model=EMBED):
    cache = DATA / "embeddings"
    cache.mkdir(exist_ok=True)
    paths = [cache / (sha256((model + "\n" + r["text"]).encode()).hexdigest() + ".json") for r in items]
    missing = [i for i, path in enumerate(paths) if not path.exists()]
    for offset in range(0, len(missing), 8):
        batch = missing[offset:offset + 8]
        values = provider.embed([items[i]["text"] for i in batch], input_type="document")
        for i, value in zip(batch, values, strict=True):
            tmp = paths[i].with_suffix(".tmp")
            tmp.write_text(json.dumps(value))
            tmp.replace(paths[i])
    for path, row in zip(paths, items, strict=True):
        row["dense"] = json.loads(path.read_text())


def build(dense=False, scopes=SCOPES):
    cfg = Settings.load()
    env = read_env(ROOT / ".env")
    if env["MILVUS_URI"].rstrip("/") != cfg.milvus_uri:
        raise ValueError("Admin and reader endpoints differ")
    admin = Milvus(cfg.milvus_uri, env["MILVUS_TOKEN"])
    # A build is pinned to one model. Never mix vector spaces on a partial failure.
    provider = configured_provider().embedders[0] if dense else None
    if dense and not provider.key:
        raise ValueError(f"Missing credentials for {provider.name}")
    data = documents()
    persist(TaskStore(), data)
    for scope in scopes:
        name = collection(scope, dense, provider.embedding_model if dense else EMBED)
        target = dict(dbName=cfg.database, collectionName=name)
        items = [{"id": key, "text": text} for key, text in texts(scope, data[scope]).items()]
        if dense:
            vectors(provider, items, provider.embedding_model)
        prepare(admin, target, dense)
        for offset in range(0, len(items), 256):
            batch = items[offset:offset + 256]
            reply = admin.call("entities/upsert", **target, data=batch)
            if reply.get("upsertCount") != len(batch):
                raise RuntimeError("Incomplete Milvus write")
        reader = Milvus(cfg.milvus_uri, cfg.milvus_token, cfg.database, name)
        for _ in range(30):
            if reader.check():
                break
            sleep(1)
        count = reader.call("entities/query", **target, filter="", outputFields=["count(*)"],
                            consistencyLevel="Strong")[0]["count(*)"]
        if int(count) != len(items):
            raise RuntimeError(f"Unexpected document count {count}")
        print(name, count, flush=True)
