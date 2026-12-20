"""Milvus REST operations. Credentials and server response bodies stay out of errors."""
import json
from urllib.request import Request, ProxyHandler, build_opener, HTTPRedirectHandler


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


class Milvus:
    def __init__(self, uri, token, database="problem_agent", collection="knowledge_v1"):
        self.uri = uri.rstrip("/")
        self.token = token
        self.database = database
        self.collection = collection

    def call(self, route, **body):
        req = Request(f"{self.uri}/v2/vectordb/{route}", json.dumps(body).encode(),
                      {"Authorization": "Bearer " + self.token, "Content-Type": "application/json"})
        timeout = 60 if route.endswith(("/create", "/upsert", "/load", "/query")) else 4
        with build_opener(ProxyHandler({}), NoRedirect()).open(req, timeout=timeout) as response:
            result = json.load(response)
        if result.get("code") != 0:
            raise RuntimeError(f"Milvus rejected {route} (code {result.get('code')})")
        return result.get("data")

    def check(self):
        data = self.call("collections/describe", dbName=self.database, collectionName=self.collection)
        return data["collectionName"] == self.collection and data.get("load") == "LoadStateLoaded"
