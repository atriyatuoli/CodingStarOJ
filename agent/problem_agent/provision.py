"""One-time development setup, separate from the service process."""
from secrets import token_hex
from time import sleep
from .config import ROOT, SERVICE_FILE, read_env, Settings
from .infrastructure.milvus import Milvus


def main():
    existing = read_env(ROOT / ".env")
    admin = Milvus(existing["MILVUS_URI"], existing["MILVUS_TOKEN"])
    user = "problem_agent_reader"
    role = "problem_agent_read"
    db, collection = admin.database, admin.collection
    if not SERVICE_FILE.exists():
        if user in admin.call("users/list") or role in admin.call("roles/list"):
            raise RuntimeError("Existing Milvus identity found. Restore the service config first.")
        SERVICE_FILE.parent.mkdir(exist_ok=True, parents=True)
        with SERVICE_FILE.open("x", encoding="utf-8") as f:
            f.write(f"PROBLEM_API_TOKEN={token_hex(32)}\n"
                    f"PROBLEM_REDIS_URL={existing['LLM_QUOTA_REDIS_URL']}\n"
                    f"PROBLEM_MILVUS_URI={admin.uri}\n"
                    f"PROBLEM_MILVUS_TOKEN={user}:{token_hex(16)}\n")
    settings = Settings.load()
    if settings.milvus_uri != admin.uri or not settings.milvus_token.startswith(user + ":"):
        raise ValueError("Check the dedicated development instance configuration")
    if db not in admin.call("databases/list"):
        admin.call("databases/create", dbName=db)
    target = dict(dbName=db, collectionName=collection)
    if not admin.call("collections/has", **target)["has"]:
        admin.call("collections/create", **target, schema={
            "autoId": False, "enabledDynamicField": False,
            "fields": [
                {"fieldName": "id", "dataType": "VarChar", "isPrimary": True,
                 "elementTypeParams": {"max_length": "128"}},
                {"fieldName": "text", "dataType": "VarChar",
                 "elementTypeParams": {"max_length": "8192", "enable_analyzer": True,
                                       "analyzer_params": {"type": "chinese"}}},
                {"fieldName": "sparse", "dataType": "SparseFloatVector"}],
            "functions": [{"name": "bm25", "type": "BM25", "inputFieldNames": ["text"],
                           "outputFieldNames": ["sparse"], "params": {}}]},
            indexParams=[{"fieldName": "sparse", "indexName": "bm25_index", "metricType": "BM25",
                          "indexType": "SPARSE_INVERTED_INDEX"}])
    # A timed-out create can leave a valid collection without its index.
    if "bm25_index" not in admin.call("indexes/list", **target):
        admin.call("indexes/create", **target, indexParams=[
            {"fieldName": "sparse", "indexName": "bm25_index", "metricType": "BM25",
             "indexType": "SPARSE_INVERTED_INDEX", "params": {"inverted_index_algo": "DAAT_MAXSCORE"}}])
    admin.call("collections/load", **target)
    if role not in admin.call("roles/list"):
        admin.call("roles/create", roleName=role)
    if user not in admin.call("users/list"):
        admin.call("users/create", userName=user, password=settings.milvus_token.split(":", 1)[1])
    admin.call("roles/grant_privilege_v2", roleName=role, privilege="CollectionReadOnly", **target)
    admin.call("users/grant_role", userName=user, roleName=role)
    reader = Milvus(admin.uri, settings.milvus_token)
    for _ in range(30):
        if reader.check():
            break
        sleep(1)
    else:
        raise RuntimeError("Collection unavailable")
    reader.call("entities/search", **target, annsField="sparse", data=["prefix sum"], limit=1,
                searchParams={"metricType": "BM25", "params": {}})
    print("Problem Agent Milvus namespace ready")


if __name__ == "__main__":
    main()
