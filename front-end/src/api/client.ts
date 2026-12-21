import type {
  CoachAction,
  CoachAssignment,
  CoachAssignmentInput,
  CoachEligibility,
  CoachSession,
  ContestAdmin,
  ContestOperation,
  ContestDetail,
  ContestSummary,
  CreateTestCaseGenerationRequest,
  CurrentUser,
  Leaderboard,
  SaveContestRequest,
  UpdateContestPublicationRequest,
  Language,
  LoginRequest,
  MySubmissionPage,
  MySubmissionQuery,
  Problem,
  ProblemAdmin,
  ProblemAdminSummary,
  ProblemSummary,
  ProblemListQuery,
  ProblemMetadataRequest,
  ProblemMetadata,
  ProblemPersonalStatus,
  ProblemTag,
  ManagedTagPage,
  ProblemSolution,
  SelfRunInput,
  SelfRunResult,
  ProblemTestCase,
  ProblemEvaluationChange,
  RegisterRequest,
  SaveProblemSolutionRequest,
  SaveProblemTestCaseRequest,
  SaveProblemRequest,
  SaveTestCaseDraftResult,
  PromoteTestCaseResult,
  Submission,
  SubmissionExecution,
  TestCaseGeneration,
  TestCaseGenerationCreated,
  CreateAiProblemGenerationRequest,
  AiProblemGeneration,
  GenerationSummary,
  AiProblemGenerationCreated,
  AiProblemGenerationHealth,
  ConfirmAiProblemGenerationPublicationRequest,
  AiProblemGenerationPublicationResult
} from '../types';

type ApiResult<T> = {
  code: number;
  message: string;
  data: T;
};

export class ApiError extends Error {
  constructor(message: string, readonly code: number, readonly errorCode?: ContestErrorCode) {
    super(message);
    this.name = 'ApiError';
  }
}

const CONTEST_ERROR_CODES = [
  'CONTEST_NOT_FOUND',
  'PROBLEM_NOT_FOUND',
  'CONTEST_NOT_DRAFT',
  'CONTEST_ALREADY_STARTED',
  'CONTEST_NOT_STARTED',
  'CONTEST_ENDED',
  'CONTEST_CANCELLED',
  'NOT_REGISTERED',
  'REGISTRATION_NOT_OPEN',
  'REGISTRATION_CLOSED',
  'SCORE_OUT_OF_RANGE',
  'WINDOW_INVALID',
  'FREEZE_AT_OUT_OF_RANGE',
  'END_AT_NOT_EXTENDABLE',
  'CONTEST_HAS_NO_PROBLEM',
  'CONTEST_PROBLEM_NOT_READY',
  'CONTEST_START_TIME_ELAPSED'
] as const;

export type ContestErrorCode = (typeof CONTEST_ERROR_CODES)[number];

const CONTEST_ERROR_MESSAGES: Record<ContestErrorCode, string> = {
  CONTEST_NOT_FOUND: '竞赛不存在或当前不可见。',
  PROBLEM_NOT_FOUND: '题目不存在或不属于本场竞赛。',
  CONTEST_NOT_DRAFT: '竞赛当前状态不允许该操作。',
  CONTEST_ALREADY_STARTED: '竞赛已经开始，无法取消。',
  CONTEST_NOT_STARTED: '竞赛尚未开始，暂时不能提交。',
  CONTEST_ENDED: '竞赛已经结束，不能继续提交。',
  CONTEST_CANCELLED: '竞赛已取消。',
  NOT_REGISTERED: '你还没有报名本场竞赛。',
  REGISTRATION_NOT_OPEN: '报名尚未开始。',
  REGISTRATION_CLOSED: '报名已经结束。',
  SCORE_OUT_OF_RANGE: '题目分值必须是 1 到 100000 之间的正整数。',
  WINDOW_INVALID: '时间窗口不合法：竞赛开始须早于结束，报名开始须早于报名结束且不晚于竞赛结束。',
  FREEZE_AT_OUT_OF_RANGE: '封榜时间必须落在竞赛开始到结束之间（含开始、不含结束）。',
  END_AT_NOT_EXTENDABLE: '已发布竞赛的结束时间只能延后，且竞赛结束后不能再修改。',
  CONTEST_HAS_NO_PROBLEM: '竞赛至少需要一道赛题才能发布。',
  CONTEST_PROBLEM_NOT_READY: '存在题目未发布、已归档、缺少可用标程或缺隐藏测试点。',
  CONTEST_START_TIME_ELAPSED: '竞赛开始时间已到或已过，请先调整开始时间再发布。'
};

/** Extracts a stable backend error code (e.g. `CONTEST_NOT_FOUND`) from a `Result.message`. */
export function resolveErrorCode(message: string | undefined): ContestErrorCode | undefined {
  if (!message) return undefined;
  for (const code of CONTEST_ERROR_CODES) {
    if (message.startsWith(code)) return code as ContestErrorCode;
  }
  return undefined;
}

/** Maps a stable error code to user-facing copy; falls back to the raw message. */
export function errorMessage(error: unknown, fallback: string): string {
  if (error instanceof ApiError) {
    if (error.errorCode) return CONTEST_ERROR_MESSAGES[error.errorCode];
    return error.message || fallback;
  }
  if (error instanceof Error) return error.message || fallback;
  return fallback;
}
export class ApiNetworkError extends Error {
  constructor(message = '网络请求失败') {
    super(message);
    this.name = 'ApiNetworkError';
  }
}

type UnauthorizedHandler = () => void;

let onUnauthorized: UnauthorizedHandler | undefined;

type CsrfToken = { headerName: string; token: string };
let pendingCsrfToken: Promise<CsrfToken> | undefined;

function csrfToken() {
  if (!pendingCsrfToken) {
    const pending = request<CsrfToken>('/api/auth/csrf');
    pendingCsrfToken = pending;
    void pending.catch(() => {
      if (pendingCsrfToken === pending) pendingCsrfToken = undefined;
    });
  }
  return pendingCsrfToken;
}

function refreshCsrfToken() {
  pendingCsrfToken = undefined;
  // Identity changes already succeeded. A failed prefetch must not report them as failed;
  // the next write still waits for a valid token and never retries a mutation automatically.
  void csrfToken().catch(() => {});
}

/** Lets the auth store clear its cached user when the session expires server-side. */
export function setUnauthorizedHandler(handler: UnauthorizedHandler) {
  onUnauthorized = handler;
}

async function request<T>(path: string, options?: RequestInit): Promise<T> {
  // A new session replaces the handler while requests for the previous cookie may still finish.
  const sessionHandler = onUnauthorized;
  const headers = new Headers(options?.headers);
  if (!headers.has('Content-Type')) headers.set('Content-Type', 'application/json');
  if (!['GET', 'HEAD', 'OPTIONS', 'TRACE'].includes((options?.method ?? 'GET').toUpperCase())) {
    const csrf = await csrfToken();
    headers.set(csrf.headerName, csrf.token);
  }
  let response: Response;
  try {
    response = await fetch(path, {
      ...options,
      headers,
      // Required so the JSESSIONID cookie is sent to the backend across the dev-server origin.
      credentials: 'include'
    });
  } catch (reason) {
    throw new ApiNetworkError(reason instanceof Error ? reason.message : undefined);
  }
  const parsed: unknown = await response.json().catch(() => null);
  const valid = parsed !== null && typeof parsed === 'object'
    && 'code' in parsed && typeof parsed.code === 'number'
    && 'message' in parsed && typeof parsed.message === 'string' && 'data' in parsed;
  if (!valid && response.ok) throw new ApiNetworkError('服务返回了无效响应，请核对操作结果后重试。');
  const body: ApiResult<T> = valid ? parsed as ApiResult<T>
    : { code: response.status, message: response.statusText, data: null as T };
  if (!response.ok || body.code !== 200) {
    const code = !response.ok && body.code === 200 ? response.status : body.code;
    if (code === 401 && sessionHandler === onUnauthorized) {
      pendingCsrfToken = undefined;
      sessionHandler?.();
    }
    if (code === 403 && body.message === 'CSRF token missing or invalid') {
      if (sessionHandler === onUnauthorized) pendingCsrfToken = undefined;
      throw new ApiError('安全凭据已过期，请重试操作。', 403);
    }
    throw new ApiError(body.message ?? response.statusText, code, resolveErrorCode(body.message));
  }
  return body.data;
}

export async function login(payload: LoginRequest) {
  const user = await request<CurrentUser>('/api/auth/login', {
    method: 'POST',
    body: JSON.stringify(payload)
  });
  refreshCsrfToken();
  return user;
}

export async function register(payload: RegisterRequest) {
  const user = await request<CurrentUser>('/api/auth/register', {
    method: 'POST',
    body: JSON.stringify(payload)
  });
  refreshCsrfToken();
  return user;
}

export async function logout() {
  await request<void>('/api/auth/logout', { method: 'POST' });
  refreshCsrfToken();
}

export function getCurrentUser() {
  return request<CurrentUser>('/api/auth/me');
}

export function listProblems(query: ProblemListQuery = {}) {
  const params = new URLSearchParams();
  if (query.keyword?.trim()) params.set('keyword', query.keyword.trim());
  if (query.difficulty) params.set('difficulty', query.difficulty);
  for (const code of query.tagCodes ?? []) params.append('tag', code);
  if (query.favoriteOnly) params.set('favoriteOnly', 'true');
  if (query.solvedOnly) params.set('solvedOnly', 'true');
  const suffix = params.toString() ? `?${params.toString()}` : '';
  return request<ProblemSummary[]>(`/api/problems${suffix}`);
}

const tagAdminPath = '/api/problem-tags/manage';

export function createTagCategory(displayName: string) {
  return request<void>(`${tagAdminPath}/categories`, {
    method: 'POST', body: JSON.stringify({ displayName })
  });
}

export function listManagedTags(filters: {
  page: number; pageSize: number; keyword: string; category: string; active?: boolean;
}, signal: AbortSignal) {
  const params = new URLSearchParams({ page: String(filters.page), pageSize: String(filters.pageSize) });
  if (filters.keyword) params.set('keyword', filters.keyword);
  if (filters.category) params.set('category', filters.category);
  if (filters.active !== undefined) params.set('active', String(filters.active));
  return request<ManagedTagPage>(`${tagAdminPath}?${params}`, { signal });
}

export function createProblemTag(tag: ProblemTag) {
  return request<string>(tagAdminPath, { method: 'POST', body: JSON.stringify(tag) });
}

export function updateProblemTag(tag: ProblemTag) {
  return request<void>(`${tagAdminPath}/${encodeURIComponent(tag.code)}`, {
    method: 'PUT', body: JSON.stringify(tag)
  });
}

export function setProblemTagActive(code: string, active: boolean) {
  return request<void>(`${tagAdminPath}/${encodeURIComponent(code)}/active?active=${active}`, { method: 'PUT' });
}

export function listProblemTags(category?: string) {
  const suffix = category ? `?category=${encodeURIComponent(category)}` : '';
  return request<ProblemTag[]>(`/api/problem-tags${suffix}`);
}

export function getProblem(id: string) {
  return request<Problem>(`/api/problems/${encodeURIComponent(id)}`);
}

export function listManagedProblems() {
  return request<ProblemAdminSummary[]>('/api/admin/problems');
}

export function getManagedProblem(id: string) {
  return request<ProblemAdmin>(`/api/admin/problems/${encodeURIComponent(id)}`);
}

export function createProblem(payload: SaveProblemRequest) {
  return request<ProblemAdmin>('/api/admin/problems', {
    method: 'POST',
    body: JSON.stringify(payload)
  });
}

export function updateProblem(id: string, payload: SaveProblemRequest) {
  return request<ProblemAdmin>(`/api/admin/problems/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body: JSON.stringify(payload)
  });
}

export function archiveProblem(id: string) {
  return request<void>(`/api/admin/problems/${encodeURIComponent(id)}`, { method: 'DELETE' });
}

export function updateProblemMetadata(id: string, payload: ProblemMetadataRequest) {
  return request<ProblemMetadata>(`/api/admin/problems/${encodeURIComponent(id)}/metadata`, {
    method: 'PUT',
    body: JSON.stringify(payload)
  });
}

export function getProblemPersonalStatus(id: string) {
  return request<ProblemPersonalStatus>(`/api/problems/${encodeURIComponent(id)}/personal-status`);
}

export function favoriteProblem(id: string) {
  return request<ProblemPersonalStatus>(`/api/problems/${encodeURIComponent(id)}/favorite`, { method: 'PUT' });
}

export function unfavoriteProblem(id: string) {
  return request<ProblemPersonalStatus>(`/api/problems/${encodeURIComponent(id)}/favorite`, { method: 'DELETE' });
}

export function restoreProblem(id: string) {
  return request<ProblemAdmin>(`/api/admin/problems/${encodeURIComponent(id)}/restore`, {
    method: 'POST'
  });
}

export function createSubmission(problemId: string, language: Language, sourceCode: string, contestId?: number, idempotencyKey: string = crypto.randomUUID()) {
  return request<{ submissionId: number; status: Submission['status'] }>('/api/submissions', {
    method: 'POST',
    body: JSON.stringify({ problemId, language, sourceCode, contestId, idempotencyKey })
  });
}

/** One editor's submission intent: preserve the key if a response was lost; edit/success starts a new intent. */
export function createSubmissionSender() {
  let pending: { content: string; key: string } | undefined;
  return async (problemId: string, language: Language, sourceCode: string, contestId?: number) => {
    const content = JSON.stringify([problemId, language, sourceCode, contestId]);
    if (!pending || pending.content !== content) pending = { content, key: crypto.randomUUID() };
    const intent = pending;
    const result = await createSubmission(problemId, language, sourceCode, contestId, intent.key);
    if (pending === intent) pending = undefined;
    return result;
  };
}

export function getSubmission(id: string | number) {
  return request<Submission>(`/api/submissions/${id}`);
}

export function getSubmissionExecution(id: string | number) {
  return request<SubmissionExecution | null>(`/api/submissions/${id}/execution`);
}

export function retrySubmission(id: string | number, requestBody: { expectedRound: number; expectedAttempt: number; reason: string; requestId: string }) {
  return request<SubmissionExecution>(`/api/submissions/${id}/retry`, {
    method: 'POST', body: JSON.stringify(requestBody)
  });
}

export function listSubmissions() {
  return request<Submission[]>('/api/submissions');
}

/**
 * 当前登录用户自己的提交历史。user id 由后端从会话取，前端不发送也不应发送。
 * 空筛选值不带进查询串，后端仍会独立校验每个参数。
 */
export function listMySubmissions(query: MySubmissionQuery = {}) {
  const params = new URLSearchParams();
  if (query.page !== undefined) params.set('page', String(query.page));
  if (query.pageSize !== undefined) params.set('pageSize', String(query.pageSize));
  const problemId = query.problemId?.trim();
  if (problemId) params.set('problemId', problemId);
  if (query.language) params.set('language', query.language);
  if (query.verdict) params.set('verdict', query.verdict);
  const suffix = params.toString() ? `?${params.toString()}` : '';
  return request<MySubmissionPage>(`/api/submissions/mine${suffix}`);
}

export function createTestCaseGeneration(
  problemId: string,
  payload: CreateTestCaseGenerationRequest,
  idempotencyKey: string
) {
  return request<TestCaseGenerationCreated>(`/api/problems/${encodeURIComponent(problemId)}/test-case-generations`, {
    method: 'POST',
    headers: { 'Idempotency-Key': idempotencyKey },
    body: JSON.stringify(payload)
  });
}

export function getTestCaseGeneration(id: string) {
  return request<TestCaseGeneration>(`/api/test-case-generations/${encodeURIComponent(id)}`);
}

export function retryAiGeneration(kind: 'INPUT' | 'PROBLEM', id: string, payload: import('../types').RetryAiTaskRequest, key: string) {
  const prefix = kind === 'INPUT' ? '/api/test-case-generations' : '/api/admin/problem-generations';
  return request<{ generationId: string }>(`${prefix}/${encodeURIComponent(id)}/retry`, {
    method: 'POST',
    headers: { 'Idempotency-Key': key },
    body: JSON.stringify(payload)
  });
}

export function saveTestCaseDrafts(id: string, candidateIds: string[]) {
  return request<SaveTestCaseDraftResult>(`/api/test-case-generations/${encodeURIComponent(id)}/save-draft`, {
    method: 'POST',
    body: JSON.stringify({ candidateIds })
  });
}

export function promoteTestCaseCandidates(id: string, candidateIds: string[], confirmReviewed: boolean, operationId?: string) {
  return request<PromoteTestCaseResult>(`/api/test-case-generations/${encodeURIComponent(id)}/promote`, {
    method: 'POST',
    body: JSON.stringify({ candidateIds, confirmReviewed, operationId })
  });
}

export function getProblemTestCase(problemKey: string, caseIndex: number) {
  return request<ProblemTestCase>(`/api/admin/problems/${encodeURIComponent(problemKey)}/test-cases/${caseIndex}`);
}

export function listProblemTestCases(problemKey: string) {
  return request<ProblemTestCase[]>(`/api/admin/problems/${encodeURIComponent(problemKey)}/test-cases`);
}

export function createProblemTestCase(problemKey: string, payload: SaveProblemTestCaseRequest) {
  return request<ProblemTestCase>(`/api/admin/problems/${encodeURIComponent(problemKey)}/test-cases`, {
    method: 'POST',
    body: JSON.stringify(payload)
  });
}

export function updateProblemTestCase(problemKey: string, caseIndex: number, payload: SaveProblemTestCaseRequest) {
  return request<ProblemTestCase>(`/api/admin/problems/${encodeURIComponent(problemKey)}/test-cases/${caseIndex}`, {
    method: 'PUT',
    body: JSON.stringify(payload)
  });
}

export function deleteProblemTestCase(problemKey: string, caseIndex: number, operationId?: string) {
  return request<ProblemEvaluationChange>(`/api/admin/problems/${encodeURIComponent(problemKey)}/test-cases/${caseIndex}`, {
    method: 'DELETE',
    headers: operationId ? { 'Idempotency-Key': operationId } : undefined
  });
}

export function listProblemSolutions(problemKey: string) {
  return request<ProblemSolution[]>(`/api/problems/${problemKey}/solutions`);
}

export function saveProblemSolution(problemKey: string, payload: SaveProblemSolutionRequest) {
  return request<ProblemSolution>(`/api/problems/${problemKey}/solutions`, {
    method: 'POST',
    body: JSON.stringify(payload)
  });
}

/** Each editor keeps one intent until its response is received; explicit retries keep the UUID. */
export const createIdempotentSender = () => {
  let pending: { content: string; key: string } | undefined;
  return async <T>(content: string, write: (key: string) => Promise<T>, prefix = ''): Promise<T> => {
    if (!pending || pending.content !== content) pending = { content, key: prefix + crypto.randomUUID() };
    const intent = pending;
    const result = await write(intent.key);
    if (pending === intent) pending = undefined;
    return result;
  };
};

export const createEvaluationChangeSender = createIdempotentSender;

const selfRunPath = (problemKey: string) => `/api/problems/${encodeURIComponent(problemKey)}/self-runs`;

export const createSelfRunSender = () => {
  const send = createIdempotentSender();
  return (problemKey: string, input: SelfRunInput) =>
    send(JSON.stringify([problemKey, input]), async requestKey => {
      const result = await request<{ runId: string }>(selfRunPath(problemKey), {
        method: 'POST', body: JSON.stringify({ ...input, requestKey })
      });
      if (!result?.runId) throw new Error('尚未确认自测任务，请重试。');
      return result;
    });
};

export const getSelfRun = (problemKey: string, runId: string, signal?: AbortSignal) =>
  request<SelfRunResult>(`${selfRunPath(problemKey)}/${encodeURIComponent(runId)}`, { signal });

export function getProblemEvaluationChange(problemKey: string, id = 'latest') {
  return request<ProblemEvaluationChange | null>(`/api/admin/problems/${encodeURIComponent(problemKey)}/evaluation-changes/${encodeURIComponent(id)}`);
}

export function resumeProblemEvaluationChange(problemKey: string, id: string) {
  return request<ProblemEvaluationChange>(`/api/admin/problems/${encodeURIComponent(problemKey)}/evaluation-changes/${encodeURIComponent(id)}/resume`, { method: 'POST' });
}

export function createAiProblemGeneration(payload: CreateAiProblemGenerationRequest, idempotencyKey: string) {
  return request<AiProblemGenerationCreated>('/api/admin/problem-generations', {
    method: 'POST',
    headers: { 'Idempotency-Key': idempotencyKey },
    body: JSON.stringify(payload)
  });
}

export function listMyProblemGenerations(page = 1) {
  return request<{ items: GenerationSummary[]; hasMore: boolean }>(`/api/admin/problem-generations?page=${page}`);
}

export function getProblemReview(id: string) {
  return request<AiProblemGeneration>(`/api/admin/problem-generations/${encodeURIComponent(id)}/review`);
}

export function getAiProblemGeneration(id: string) {
  return request<AiProblemGeneration>(`/api/admin/problem-generations/${encodeURIComponent(id)}`);
}

export function openGenerationEvents(id: string, after: number) {
  return new EventSource(`/api/admin/problem-generations/${encodeURIComponent(id)}/events?after=${after}`,
    { withCredentials: true });
}

export function approveProblemDraft(id: string, version: string) {
  return request<AiProblemGenerationCreated>(`/api/admin/problem-generations/${encodeURIComponent(id)}/approve-draft`, {
    method: 'POST',
    body: JSON.stringify({ version, confirm: true })
  });
}

/** Confirms the reviewed version and publishes it with a client-supplied idempotency key. */
export function confirmAiProblemGenerationPublication(
  id: string,
  payload: ConfirmAiProblemGenerationPublicationRequest,
  idempotencyKey: string
) {
  return request<AiProblemGenerationPublicationResult>(
    `/api/admin/problem-generations/${encodeURIComponent(id)}/publish`,
    {
      method: 'POST',
      headers: { 'Idempotency-Key': idempotencyKey },
      body: JSON.stringify(payload)
    }
  );
}

export function checkAiProblemGenerationHealth() {
  return request<AiProblemGenerationHealth>('/api/admin/problem-generations/health');
}

export function probeAiProblemGeneration() {
  return request<AiProblemGenerationHealth>('/api/admin/problem-generations/probe', { method: 'POST' });
}
export function listContests() {
  return request<ContestSummary[]>('/api/contests');
}

export function getContest(id: number | string) {
  return request<ContestDetail>(`/api/contests/${encodeURIComponent(String(id))}`);
}

export function registerForContest(id: number | string) {
  return request<boolean>(`/api/contests/${encodeURIComponent(String(id))}/registration`, { method: 'POST' });
}

export function getContestLeaderboard(id: number | string, page = 1, pageSize = 50) {
  const params = new URLSearchParams();
  params.set('page', String(page));
  params.set('pageSize', String(pageSize));
  return request<Leaderboard>(`/api/contests/${encodeURIComponent(String(id))}/leaderboard?${params.toString()}`);
}

export function getContestProblem(contestId: number | string, problemKey: string) {
  return request<Problem>(`/api/contests/${encodeURIComponent(String(contestId))}/problems/${encodeURIComponent(problemKey)}`);
}

export function listManagedContests() {
  return request<ContestAdmin[]>('/api/admin/contests');
}

export function getManagedContest(id: number | string) {
  return request<ContestAdmin>(`/api/admin/contests/${encodeURIComponent(String(id))}`);
}

export function getContestOperation(id: number | string, operationId: string) {
  return request<ContestOperation>(`/api/admin/contests/${encodeURIComponent(String(id))}/operations/${encodeURIComponent(operationId)}`);
}

export function createContest(payload: SaveContestRequest) {
  return request<ContestAdmin>('/api/admin/contests', {
    method: 'POST',
    body: JSON.stringify(payload)
  });
}

export function updateContest(id: number | string, payload: SaveContestRequest | UpdateContestPublicationRequest) {
  return request<ContestAdmin>(`/api/admin/contests/${encodeURIComponent(String(id))}`, {
    method: 'PUT',
    body: JSON.stringify(payload)
  });
}

export function publishContest(id: number | string, operationId: string = crypto.randomUUID()) {
  return request<ContestAdmin>(`/api/admin/contests/${encodeURIComponent(String(id))}/publish`, {
    method: 'POST', headers: { 'Idempotency-Key': operationId }
  });
}

export function cancelContest(id: number | string, operationId: string = crypto.randomUUID()) {
  return request<ContestAdmin>(`/api/admin/contests/${encodeURIComponent(String(id))}/cancel`, {
    method: 'POST', headers: { 'Idempotency-Key': operationId }
  });
}

/** Reuse an uncertain command key only for the same explicit intent. */
export function createContestCommandSender() {
  let pending: { content: string; key: string } | undefined;
  return async (action: 'publish' | 'cancel', contestId: number | string) => {
    const content = JSON.stringify([action, contestId]);
    if (!pending || pending.content !== content) pending = { content, key: crypto.randomUUID() };
    const intent = pending;
    const result = await (action === 'publish' ? publishContest(contestId, intent.key) : cancelContest(contestId, intent.key));
    if (pending === intent) pending = undefined;
    return result;
  };
}

export function publishContestProblem(contestId: number | string, problemKey: string) {
  return request<ContestAdmin>(
    `/api/admin/contests/${encodeURIComponent(String(contestId))}/problems/${encodeURIComponent(problemKey)}/publish`,
    { method: 'POST' }
  );
}

export function getManagedContestLeaderboard(id: number | string, page = 1, pageSize = 50) {
  const params = new URLSearchParams();
  params.set('page', String(page));
  params.set('pageSize', String(pageSize));
  return request<Leaderboard>(`/api/admin/contests/${encodeURIComponent(String(id))}/leaderboard?${params.toString()}`);
}
export const getCoachEligibility = (submissionId: number | string) =>
  request<CoachEligibility>(`/api/coach/submissions/${encodeURIComponent(submissionId)}/eligibility`);

const startCoachSession = (submissionId: number | string, requestId: string, providerDisclosure: string) =>
  request<{ id: string }>(`/api/coach/submissions/${encodeURIComponent(submissionId)}/sessions`, {
    method: 'POST', body: JSON.stringify({ consent: true, providerDisclosure, requestId })
  });

export const getCoachSession = (id: string) => request<CoachSession>(`/api/coach/sessions/${encodeURIComponent(id)}`);
export const sendCoachAction = (id: string, action: CoachAction, requestId: string, candidateId?: string) =>
  request<{ id: string }>(`/api/coach/sessions/${encodeURIComponent(id)}/actions`, {
    method: 'POST', body: JSON.stringify({ action, requestId, candidateId })
  });
export const predictCoachOutput = (id: string, candidateId: string, prediction: string) =>
  request<void>(`/api/coach/sessions/${encodeURIComponent(id)}/prediction`, {
    method: 'POST', body: JSON.stringify({ candidateId, prediction })
  });
export const deleteCoachSession = (id: string) =>
  request<void>(`/api/coach/sessions/${encodeURIComponent(id)}`, { method: 'DELETE' });

/** Bind consent and subsequent commands to one submission, retaining an unacknowledged intent for an explicit retry. */
export const createCoachCommandSender = (submissionId: number | string) => {
  const send = createIdempotentSender();
  return {
    start: (providerDisclosure: string, serverTimeMillis: number) =>
      send(JSON.stringify(['START', providerDisclosure]), (key) => startCoachSession(submissionId, key, providerDisclosure), `${serverTimeMillis}_`),
    act: (sessionId: string, action: CoachAction, candidateId?: string) =>
      send(JSON.stringify([sessionId, action, candidateId]), (key) => sendCoachAction(sessionId, action, key, candidateId))
  };
};

export const getPracticeEligibility = (problemKey: string) =>
  request<{ allowed: boolean; userId: number }>(`/api/coach/practice/eligibility?problemKey=${encodeURIComponent(problemKey)}`);

export interface ChatSummary { id: string; problemKey: string; expiresAt: number }
export interface ChatPreview { statement: string; sourceCode: string | null; providerDisclosure: string }
export interface ChatAsk { requestId: string; question: string; statement: boolean; submissionId: number | null; snippet: string | null }
export interface ChatTurn { seq: number; ask: ChatAsk; status: string; message: string; mode: string; goal: string; idea: string }
const chatPath = '/api/coach/chat';
export const coachChat = {
  list: () => request<ChatSummary[]>(chatPath),
  preview: (problemKey: string, submission?: string) => request<ChatPreview>(
    chatPath + '/preview?' + new URLSearchParams({ problemKey, ...(submission ? { submissionId: submission } : {}) })),
  create: (problemKey: string, providerDisclosure: string, requestId: string) => request<ChatSummary>(chatPath, {
    method: 'POST', body: JSON.stringify({ consent: true, problemKey, providerDisclosure, requestId })
  }),
  read: (id: string) => request<ChatTurn[]>(chatPath + '/' + encodeURIComponent(id)),
  ask: (id: string, ask: ChatAsk) => request<void>(chatPath + '/' + encodeURIComponent(id), {
    method: 'POST', body: JSON.stringify(ask)
  }),
  delete: (id: string) => request<void>(chatPath + '/' + encodeURIComponent(id), { method: 'DELETE' }),
  progress: (id: string) => new EventSource(chatPath + '/' + encodeURIComponent(id) + '/events')
};

const coachAssignments = '/api/admin/coach/assignments';
export const listCoachAssignments = () => request<CoachAssignment[]>(coachAssignments);
export const saveCoachAssignment = (assignment: CoachAssignmentInput, id?: number) =>
  request<CoachAssignment>(id === undefined ? coachAssignments : `${coachAssignments}/${id}`, {
    method: id === undefined ? 'POST' : 'PUT', body: JSON.stringify(assignment)
  });
export const removeCoachAssignment = (id: number) => request<void>(`${coachAssignments}/${id}`, { method: 'DELETE' });

export interface Evaluation {
  id: string; context: string; left: string; right: string;
  choice?: string; correction?: string; original?: string; boundary?: string;
  disagreement?: boolean; failures?: string[]; leftStrategy?: string; rightStrategy?: string;
}
const evaluations = '/api/admin/coach/evaluations';
export const listEvaluations = (download = false) => request<Evaluation[]>(evaluations + (download ? '/export' : ''));
export const saveEvaluation = (id: string, choice: string, correction: string) =>
  request<void>(evaluations + '/' + encodeURIComponent(id), {
    method: 'POST', body: JSON.stringify({ choice, correction })
  });
