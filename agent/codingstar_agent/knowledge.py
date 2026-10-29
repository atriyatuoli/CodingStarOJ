"""Project-owned Markdown knowledge, indexed with Milvus's built-in BM25 function."""
from __future__ import annotations

import argparse
from collections import Counter
from contextvars import ContextVar
from dataclasses import dataclass, replace
import hashlib
import http.client
import json
import logging
import math
from pathlib import Path, PurePosixPath
import re
import time
from typing import Any, Callable
from redis import RedisError
from urllib import error, request

from .config import Settings
from .schemas import GenerateRequest
from .coordination import CoordinationUnavailable, KnowledgeSyncGuard, knowledge_sync_state
from .transport import ProviderTransport


VERSION = 'milvus-bm25-v1'
DESCRIPTION = 'CodingStarOJ curated test-input knowledge / ' + VERSION
MAX_RESPONSE_BYTES = 512 * 1024
MAX_CHUNKS = 2000
_LOG = logging.getLogger(__name__)
current_retrieval_audit: ContextVar[dict[str, Any] | None] = ContextVar('retrieval_audit', default=None)


class KnowledgeError(RuntimeError):
    pass


def public_source(value: str) -> bool:
    path = PurePosixPath(value)
    return (value.endswith('.md') and path.as_posix() == value and not path.is_absolute()
            and ':' not in value and '\\' not in value and value.isprintable()
            and not any(part.startswith('.') for part in path.parts))


@dataclass(frozen=True)
class KnowledgeHit:
    id: str
    title: str
    source: str
    revision: str
    score: float
    text: str

    def citation(self) -> dict[str, Any]:
        return {key: getattr(self, key) for key in ('id', 'title', 'source', 'revision', 'score')}


@dataclass(frozen=True)
class RetrievalResult:
    status: str = 'DISABLED'
    hits: tuple[KnowledgeHit, ...] = ()
    duration_ms: int = 0

    def prompt_data(self) -> list[dict[str, Any]]:
        return [dict(hit.citation(), text=hit.text) for hit in self.hits]

    def audit(self) -> dict[str, Any]:
        # No query, retrieved text, prompts, hidden-input hashes, or credentials.
        return {
            'version': VERSION, 'mode': 'BM25', 'status': self.status,
            'durationMs': self.duration_ms,
            'contextChars': sum(len(hit.text) for hit in self.hits),
            'sources': [hit.citation() for hit in self.hits],
        }


def load_chunks(directory: str) -> list[dict[str, str]]:
    root = Path(directory).resolve(strict=True)
    files = sorted(root.rglob('*.md'))
    if not files or len(files) > 128:
        raise KnowledgeError('Knowledge directory must contain between 1 and 128 Markdown files')
    chunks = []
    total_bytes = 0
    for path in files:
        if not path.resolve().is_relative_to(root):
            raise KnowledgeError('Knowledge files must stay inside KNOWLEDGE_DIR')
        size = path.stat().st_size
        total_bytes += size
        if size > 256 * 1024 or total_bytes > 2 * 1024 * 1024:
            raise KnowledgeError('Knowledge files exceed the import byte limit')
        source = path.relative_to(root).as_posix()
        if not public_source(source) or len(source.encode('utf-8')) > 256:
            raise KnowledgeError('Knowledge source path is too long')
        text = path.read_text(encoding='utf-8-sig').strip()
        title = path.stem
        heading = ''
        parts = re.split(r'(?m)^(#{1,3})[ \t]+(.+)$', text)
        sections = [(title, parts[0])]
        for index in range(1, len(parts), 3):
            if parts[index] == '#':
                title = parts[index + 1].strip()
            heading = parts[index + 1].strip()
            sections.append((title if heading == title else f'{title} / {heading}', parts[index + 2]))
        chunk_index = 0
        for section_title, body in sections:
            body = body.strip()
            for offset in range(0, len(body), 1100):
                content = body[offset:offset + 1200]
                if not content.strip():
                    continue
                chunk_text = section_title[:160] + '\n' + content
                identity = f'{source}:{chunk_index}'
                chunks.append({
                    'id': 'kt_' + hashlib.sha256(identity.encode()).hexdigest()[:24],
                    'title': section_title.encode('utf-8')[:480].decode('utf-8', errors='ignore')[:160],
                    'source': source,
                    'revision': hashlib.sha256(chunk_text.encode()).hexdigest()[:16],
                    'text': chunk_text,
                })
                chunk_index += 1
        if len(chunks) > MAX_CHUNKS:
            raise KnowledgeError('Knowledge directory contains too many chunks')
    if not chunks:
        raise KnowledgeError('Refusing to synchronize an empty knowledge corpus')
    return chunks


def retrieval_query(value: GenerateRequest) -> str:
    # An explicit projection: never serialize GenerateRequest/existingSummary.
    problem = value.problem
    return '\n'.join([
        problem.title[:300], problem.constraints_text[:800],
        problem.input_description[:800], problem.description[:1500],
        value.generation.additional_requirements[:500],
    ])[:4000].strip()


class MilvusKnowledgeBase:
    def __init__(self, settings: Settings, *, clock: Callable[[], float] = time.monotonic):
        self.settings = settings
        self.clock = clock
        # This service is on the private LAN; do not forward its token to a proxy or redirect.
        self._opener = ProviderTransport(MAX_RESPONSE_BYTES, trust_env=False)

    def _post(self, path: str, payload: dict[str, Any], timeout: float | None = None) -> Any:
        if not self.settings.rag_enabled:
            raise KnowledgeError('RAG_ENABLED must be true to access the knowledge database')
        timeout = self.settings.milvus_timeout_seconds if timeout is None else timeout
        if timeout <= 0:
            raise KnowledgeError('Knowledge retrieval deadline reached')
        req = request.Request(
            self.settings.milvus_uri.rstrip('/') + '/v2/vectordb/' + path,
            data=json.dumps(payload, ensure_ascii=False).encode(),
            headers={'Authorization': 'Bearer ' + self.settings.milvus_token,
                     'Content-Type': 'application/json', 'Request-Timeout': str(max(1, math.ceil(timeout)))},
            method='POST',
        )
        try:
            with self._opener.open(req, timeout=timeout) as response:
                if response.status != 200:
                    raise KnowledgeError('Milvus HTTP response is not successful')
                body = response.read(MAX_RESPONSE_BYTES + 1)
                if len(body) > MAX_RESPONSE_BYTES:
                    raise KnowledgeError('Milvus response exceeds the byte limit')
                result = json.loads(body)
        except error.HTTPError as exc:
            exc.close()
            raise KnowledgeError(f'Milvus HTTP request failed ({exc.code})') from None
        except (OSError, error.URLError, http.client.HTTPException, ValueError) as exc:
            raise KnowledgeError('Milvus connection or response failed') from None
        if not isinstance(result, dict) or result.get('code') != 0:
            raise KnowledgeError('Milvus rejected the knowledge operation')
        return result.get('data')

    def _collection_payload(self) -> dict[str, Any]:
        def varchar(name, length, **options):
            return dict(fieldName=name, dataType='VarChar', elementTypeParams={'max_length': str(length)}, **options)
        text = varchar('text', 8192)
        text['elementTypeParams'].update(enable_analyzer=True, analyzer_params={'type': 'chinese'})
        return {
            'collectionName': self.settings.milvus_collection,
            'description': DESCRIPTION,
            'schema': {
                'autoId': False, 'enabledDynamicField': False, 'description': DESCRIPTION,
                'fields': [varchar('id', 64, isPrimary=True), varchar('title', 480),
                           varchar('source', 256), varchar('revision', 16), text,
                           {'fieldName': 'sparse', 'dataType': 'SparseFloatVector'}],
                'functions': [{'name': 'knowledge_bm25', 'type': 'BM25',
                               'inputFieldNames': ['text'], 'outputFieldNames': ['sparse'], 'params': {}}],
            },
            'indexParams': [{'fieldName': 'sparse', 'indexName': 'knowledge_bm25_index',
                             'metricType': 'BM25', 'indexType': 'SPARSE_INVERTED_INDEX',
                             'params': {'inverted_index_algo': 'DAAT_MAXSCORE'}}],
            'params': {'consistencyLevel': 'Strong', 'shardsNum': 1},
        }

    def sync(self, *, guard: KnowledgeSyncGuard | None = None) -> dict[str, int]:
        # Validate the entire local corpus before making any database mutations.
        chunks = load_chunks(self.settings.knowledge_dir)
        collection = {'collectionName': self.settings.milvus_collection}
        # Index creation and a first load can take longer than an online lookup.
        def post(path, payload):
            if guard is not None:
                guard.assert_owned()
            return self._post(path, payload, timeout=30.0)
        exists = post('collections/has', collection)
        if not isinstance(exists, dict) or not isinstance(exists.get('has'), bool):
            raise KnowledgeError('Invalid Milvus collection response')
        if not exists['has']:
            post('collections/create', self._collection_payload())
        description = post('collections/describe', collection)
        if not isinstance(description, dict) or description.get('description') != DESCRIPTION:
            raise KnowledgeError('Collection is not managed by this knowledge schema; choose another MILVUS_COLLECTION')
        post('collections/load', collection)
        existing = post('entities/query', dict(collection, filter='id != ""',
                                                     outputFields=['id'], limit=MAX_CHUNKS + 1,
                                                     consistencyLevel='Strong'))
        if (not isinstance(existing, list) or len(existing) > MAX_CHUNKS
                or any(not isinstance(row, dict) or not isinstance(row.get('id'), str) for row in existing)):
            raise KnowledgeError('Knowledge collection exceeds the synchronization limit')
        for offset in range(0, len(chunks), 64):
            post('entities/upsert', dict(collection, data=chunks[offset:offset + 64]))
        current_ids = {chunk['id'] for chunk in chunks}
        stale_ids = [row['id'] for row in existing if row['id'] not in current_ids]
        for offset in range(0, len(stale_ids), 64):
            post('entities/delete', dict(collection, filter='id in ' + json.dumps(stale_ids[offset:offset + 64])))
        post('collections/flush', collection)
        return {'files': len({chunk['source'] for chunk in chunks}), 'chunks': len(chunks), 'deleted': len(stale_ids)}

    def search(self, query: str, *, timeout: float | None = None) -> tuple[KnowledgeHit, ...]:
        if not query.strip():
            return ()
        timeout = min(self.settings.milvus_timeout_seconds,
                      self.settings.milvus_timeout_seconds if timeout is None else timeout)
        rows = self._post('entities/search', {
            'collectionName': self.settings.milvus_collection, 'data': [query[:4000]],
            'annsField': 'sparse', 'limit': self.settings.rag_top_k * 2,
            'outputFields': ['id', 'title', 'source', 'revision', 'text'],
            'searchParams': {'metricType': 'BM25', 'params': {}}, 'consistencyLevel': 'Strong',
        }, timeout)
        if not isinstance(rows, list):
            raise KnowledgeError('Invalid Milvus search response')
        selected = []
        seen = set()
        sources: Counter[str] = Counter()
        remaining = self.settings.rag_max_context_chars
        for row in rows:
            if not isinstance(row, dict):
                raise KnowledgeError('Invalid Milvus knowledge hit')
            strings = {key: row.get(key) for key in ('id', 'title', 'source', 'revision', 'text')}
            if any(not isinstance(value, str) or not value.strip() for value in strings.values()):
                raise KnowledgeError('Invalid Milvus knowledge fields')
            try:
                for value in strings.values():
                    value.encode('utf-8')
            except UnicodeError:
                raise KnowledgeError('Invalid UTF-8 in Milvus knowledge fields') from None
            if (not re.fullmatch(r'kt_[0-9a-f]{24}', strings['id'])
                    or not re.fullmatch(r'[0-9a-f]{16}', strings['revision'])
                    or not public_source(strings['source']) or not strings['title'].isprintable()
                    or len(strings['title']) > 160 or len(strings['source']) > 256
                    or len(strings['text']) > 8192):
                raise KnowledgeError('Milvus knowledge fields exceed the schema limits')
            score = row.get('distance')
            if isinstance(score, bool) or not isinstance(score, (int, float)) or not math.isfinite(score):
                raise KnowledgeError('Invalid Milvus knowledge score')
            if score <= 0 or strings['id'] in seen or sources[strings['source']] >= 2:
                continue
            if remaining < 100 or len(selected) >= self.settings.rag_top_k:
                break
            hit = KnowledgeHit(**strings, score=float(score))
            hit = replace(hit, text=hit.text[:remaining])
            selected.append(hit)
            seen.add(hit.id)
            sources[hit.source] += 1
            remaining -= len(hit.text)
        return tuple(selected)

    def retrieve(self, value: GenerateRequest, remaining_seconds: float) -> RetrievalResult:
        if not self.settings.rag_enabled:
            return RetrievalResult()
        started = self.clock()
        deadline = started + min(remaining_seconds, self.settings.milvus_timeout_seconds)
        try:
            if remaining_seconds <= 0:
                raise KnowledgeError('Knowledge retrieval deadline reached')
            if self.settings.llm_quota_redis_url:
                before = knowledge_sync_state(self.settings, min(1, deadline - self.clock()))
                if before[0]:
                    raise KnowledgeError('Knowledge synchronization is incomplete')
            hits = self.search(retrieval_query(value), timeout=deadline - self.clock())
            if self.settings.llm_quota_redis_url:
                remaining = deadline - self.clock()
                if remaining <= 0 or knowledge_sync_state(self.settings, min(1, remaining)) != before:
                    raise KnowledgeError('Knowledge synchronization overlapped retrieval')
            status = 'HIT' if hits else 'EMPTY'
        except (KnowledgeError, CoordinationUnavailable, RedisError, OSError):
            _LOG.warning('Milvus knowledge retrieval unavailable; continuing the existing validation workflow')
            hits, status = (), 'UNAVAILABLE'
        return RetrievalResult(status, hits, max(0, int((self.clock() - started) * 1000)))


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['sync', 'search', 'manifest', 'sync-status', 'unlock-sync'])
    parser.add_argument('query', nargs='?', default='')
    parser.add_argument('--confirm-sync', action='store_true')
    parser.add_argument('--lock-token')
    parser.add_argument('--confirm-sync-stopped', action='store_true')
    args = parser.parse_args()
    if args.action == 'sync' and not args.confirm_sync:
        parser.error('sync requires --confirm-sync; it updates only the curated knowledge collection')
    if args.action == 'unlock-sync' and (not args.lock_token or not args.confirm_sync_stopped):
        parser.error('unlock-sync requires --lock-token and --confirm-sync-stopped after reconciling Milvus operations')
    database = MilvusKnowledgeBase(Settings.from_env())
    try:
        if args.action == 'sync':
            with KnowledgeSyncGuard(database.settings) as guard:
                result = database.sync(guard=guard)
        elif args.action in ('sync-status', 'unlock-sync'):
            guard = KnowledgeSyncGuard(database.settings)
            try:
                result = guard.status() if args.action == 'sync-status' else {'released': guard.release(args.lock_token)}
            finally:
                guard.client.close()
        elif args.action == 'manifest':
            chunks = load_chunks(database.settings.knowledge_dir)
            result = {'version': VERSION, 'chunks': len(chunks), 'sources': [
                {key: chunk[key] for key in ('id', 'source', 'title', 'revision')} for chunk in chunks]}
        else:
            result = [hit.citation() for hit in database.search(args.query)]
        print(json.dumps(result, ensure_ascii=False, indent=2))
    except (KnowledgeError, CoordinationUnavailable, OSError, UnicodeError):
        parser.exit(1, 'Knowledge operation failed; inspect sync-status before retrying a synchronization.\n')


if __name__ == '__main__':
    main()
