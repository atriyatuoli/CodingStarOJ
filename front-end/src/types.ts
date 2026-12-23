export const judgingLanguages = ['JAVA21', 'CPP17', 'C17', 'PYTHON3'] as const;
export type Language = typeof judgingLanguages[number];
export type AiGenerationLanguage = Language;
export interface SelfRunInput {
  language: Language;
  sourceCode: string;
  stdin: string;
}

export type SelfRunStatus = 'QUEUED' | 'RUNNING' | 'SUCCEEDED' | 'COMPILE_ERROR' | 'RUNTIME_ERROR'
  | 'TIME_LIMIT' | 'MEMORY_LIMIT' | 'OUTPUT_LIMIT' | 'BUSY' | 'SYSTEM_ERROR';

export interface SelfRunResult {
  runId: string;
  status: SelfRunStatus;
  stdout: string | null;
  stderr: string | null;
  diagnostics: string | null;
  timeMs: number | null;
  memoryKb: number | null;
}

export type ProblemStatementFormat = 'PLAIN' | 'MARKDOWN' | 'LATEX';
export type ProblemDifficulty = 'UNSET' | 'EASY' | 'MEDIUM' | 'HARD';
export type ProblemPublicationStatus = 'DRAFT' | 'PUBLISHED';
export type ProblemTagCategory = string;
export type UserRole = 'STUDENT' | 'TEACHER';
export type AiProblemGenerationHealthStatus = 'UP' | 'DOWN';
export type SubmissionStatus = 'WAITING_REJUDGE' | 'WAITING_DISPATCH' | 'RETRY_PENDING' | 'QUEUED' | 'COMPILING' | 'RUNNING' | 'FINISHED' | 'FAILED';
export type Verdict = 'PENDING' | 'ACCEPTED' | 'WRONG_ANSWER' | 'COMPILE_ERROR' | 'RUNTIME_ERROR' | 'TIME_LIMIT_EXCEEDED' | 'MEMORY_LIMIT_EXCEEDED' | 'SYSTEM_ERROR';
export type CaseStatus = 'ACCEPTED' | 'WRONG_ANSWER' | 'RUNTIME_ERROR' | 'TIME_LIMIT_EXCEEDED' | 'MEMORY_LIMIT_EXCEEDED' | 'SYSTEM_ERROR';

export interface ProblemTag {
  code: string;
  category: ProblemTagCategory;
  displayName: string;
}

export interface ManagedProblemTag extends ProblemTag {
  active: boolean;
  problemCount: number;
}

export interface ManagedTagPage {
  items: ManagedProblemTag[];
  page: number;
  pageSize: number;
  total: number;
  categoryCounts: Record<string, number>;
}

export interface ProblemPersonalStatus {
  personalStateAvailable: boolean;
  favorite: boolean;
  solved: boolean;
}

export interface ProblemMetadata {
  difficulty: ProblemDifficulty;
  tags: ProblemTag[];
}

export interface ProblemMetadataRequest {
  difficulty: ProblemDifficulty;
  tagCodes: string[];
}

export interface ProblemListQuery {
  keyword?: string;
  difficulty?: ProblemDifficulty;
  tagCodes?: string[];
  favoriteOnly?: boolean;
  solvedOnly?: boolean;
}

export interface AiProblemGenerationHealth {
  status: AiProblemGenerationHealthStatus;
  message: string;
}

export interface ProblemSummary {
  id: string;
  title: string;
  timeLimitMs: number;
  memoryLimitMb: number;
  supportedLanguages: Language[];
  referenceReady: boolean;
  publicationStatus: ProblemPublicationStatus;
  difficulty: ProblemDifficulty;
  tags: ProblemTag[];
  personalStateAvailable: boolean;
  favorite: boolean;
  solved: boolean;
}

export interface ProblemSample {
  index: number;
  inputData: string;
  outputData: string;
}

export interface Problem extends ProblemSummary {
  languageLimits?: Partial<Record<Language, { timeLimitMs: number; memoryLimitMb: number }>>;
  statementFormat: ProblemStatementFormat;
  statementContent: string;
  description: string;
  inputDescription: string;
  outputDescription: string;
  sampleInput: string;
  sampleOutput: string;
  constraints: string;
  archived: boolean;
  samples?: ProblemSample[];
}

export interface ProblemAdminSummary extends ProblemSummary {
  domainId: number;
  archived: boolean;
  hiddenByContest?: boolean | null;
  createdAt: string;
  updatedAt: string;
}

export interface ProblemAdmin extends Problem {
  createdAt: string;
  updatedAt: string;
}

export interface ProblemTestCase {
  fileBacked?: boolean;
  inputBytes?: number;
  outputBytes?: number;
  operation?: ProblemEvaluationChange;
  caseIndex: number;
  inputData: string;
  expectedOutput: string;
  sample: boolean;
  createdAt: string;
}

export interface SaveProblemTestCaseRequest {
  operationId?: string;
  inputData: string;
  expectedOutput: string;
}

export interface SaveProblemRequest {
  statementFormat: ProblemStatementFormat;
  statementContent: string;
  problemKey?: string;
  title: string;
  description: string;
  inputDescription: string;
  outputDescription: string;
  sampleInput: string;
  sampleOutput: string;
  constraints: string;
  timeLimitMs: number;
  memoryLimitMb: number;
  supportedLanguages: Language[];
}

export interface CaseResult {
  index: number;
  status: CaseStatus;
  timeMs: number;
  timeUs?: number;
  memoryKb: number;
  cpuTimeUs?: number;
  wallTimeUs?: number;
  rawMemoryKb?: number;
  memoryBaselineKb?: number;
  metricsVersion?: string;
  message: string;
  expectedOutput: string;
  actualOutput: string;
  sample: boolean;
  outputHidden: boolean;
}

export interface CurrentUser {
  userId: number;
  username: string;
  nickname: string;
  role: UserRole;
}

export interface LoginRequest {
  username: string;
  password: string;
}

export interface RegisterRequest extends LoginRequest {
  nickname?: string;
  role: UserRole;
  teacherInviteCode?: string;
}

export interface Submission {
  submissionId: number;
  userId: number;
  problemId: string;
  language: Language;
  status: SubmissionStatus;
  verdict: Verdict;
  evaluationVersion?: string | null;
  evaluationRound?: number;
  evaluationBasis?: 'FIXED' | 'LEGACY';
  scoringPolicy?: string | null;
  compileOutput: string;
  runtimeMessage: string;
  createdAt: string;
  startedAt?: string;
  finishedAt?: string;
  evaluatedCaseCount?: number;
  passedCaseCount?: number;
  cases: CaseResult[];
}

export interface SubmissionExecution {
  state: 'WAITING_DISPATCH' | 'READY' | 'RUNNING' | 'RETRY_WAIT' | 'EXHAUSTED' | 'DONE';
  evaluationRound: number;
  attempt: number;
  executionAttempts: number;
  cycleAttempts: number;
  maxAttempts: number;
  nextRetryAt: string | null;
  retryAfterMs: number | null;
  failureCode: string | null;
  teacherRetryAllowed: boolean;
  audit: Array<{ attempt: number; event: string; reason: string | null; actorId: number | null; createdAt: string }>;
}

/** “我的提交”列表筛选条件；空字段不会发往后端。 */
export interface MySubmissionQuery {
  page?: number;
  pageSize?: number;
  problemId?: string;
  language?: Language;
  verdict?: Verdict;
}

/** 列表行摘要：不含源码、编译输出、运行输出与测试点。 */
export interface SubmissionSummary {
  submissionId: number;
  problemId: string;
  language: Language;
  status: SubmissionStatus;
  verdict: Verdict;
  createdAt: string;
}

export interface MySubmissionPage {
  items: SubmissionSummary[];
  page: number;
  pageSize: number;
  total: number;
  totalPages: number;
}

export type TestCaseGenerationStrategy = 'BALANCED' | 'BOUNDARY' | 'RANDOM' | 'CUSTOM';
export type TestCaseCategory =
  | 'NORMAL'
  | 'BOUNDARY'
  | 'MINIMUM'
  | 'MAXIMUM'
  | 'RANDOM'
  | 'ADVERSARIAL'
  | 'NO_SOLUTION';
export type TestCaseGenerationStatus =
  | 'QUEUED'
  | 'GENERATING'
  | 'VALIDATING'
  | 'EXECUTING'
  | 'SUCCEEDED'
  | 'PARTIAL_SUCCESS'
  | 'UNCERTAIN'
  | 'FAILED'
  | 'CANCELLED';
export type TestCaseGenerationStage =
  | 'WAITING_DISPATCH'
  | 'WAITING_RESOURCE'
  | 'PREPARING'
  | 'QUEUED'
  | 'SPEC'
  | 'GENERATE'
  | 'VALIDATE'
  | 'EXECUTE'
  | 'SCORE'
  | 'COMPLETE'
  | 'UNCERTAIN'
  | 'FAILED'
  | 'CANCELLED';
export type TestCandidateValidationStatus =
  | 'INPUT_VALID'
  | 'INVALID_FORMAT'
  | 'DUPLICATE'
  | 'LIMIT_EXCEEDED'
  | 'SPEC_VIOLATION'
  | 'SEMANTIC_REJECTED'
  | 'SOLUTION_FAILED'
  | 'SOLUTION_DISAGREEMENT'
  | 'OUTPUT_TOO_LARGE'
  | 'READY';

export interface CreateTestCaseGenerationRequest {
  caseCount: number;
  strategy?: TestCaseGenerationStrategy;
  categories?: TestCaseCategory[];
  avoidExistingCases?: boolean;
  seed?: number;
  additionalRequirements?: string;
}

export interface TestCaseGenerationCreated {
  generationId: string;
  problemId: string;
  status: TestCaseGenerationStatus;
  requestedCount: number;
  createdAt: string;
}

export interface TestInputCandidate {
  candidateId: string;
  category: TestCaseCategory;
  inputData: string;
  expectedOutput?: string;
  explanation: string;
  coveredRisks: string[];
  validationStatus: TestCandidateValidationStatus;
  warnings: string[];
  validationDetail?: string;
  solutionAgreement?: string;
  oracleFingerprint?: string;
  discriminationScore?: number;
  saved: boolean;
  promoted: boolean;
  promotedCaseIndex?: number;
  reviewedBy?: number;
  reviewedAt?: string;
}

export interface KnowledgeRetrieval {
  version: string;
  mode: 'BM25';
  status: 'DISABLED' | 'HIT' | 'EMPTY' | 'UNAVAILABLE';
  durationMs: number;
  contextChars: number;
  sources: Array<{ id: string; title: string; source: string; revision: string; score: number }>;
}

export interface TestCaseGeneration extends TestCaseGenerationCreated {
  execution?: AiTaskExecution | null;
  stage: TestCaseGenerationStage;
  inputSpec?: string;
  generatedCount: number;
  validCount: number;
  candidates: TestInputCandidate[];
  warnings: string[];
  errorMessage?: string;
  finishedAt?: string;
  knowledgeRetrieval?: KnowledgeRetrieval | null;
}

export interface SaveTestCaseDraftResult {
  savedCount: number;
  draftIds: string[];
}

export interface PromoteTestCaseResult {
  operation?: ProblemEvaluationChange;
  promotedCount: number;
  caseIndexes: number[];
}

export interface ProblemSolution {
  operation?: ProblemEvaluationChange;
  id: number;
  language: Language;
  sourceCode: string;
  version: number;
  active: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface SaveProblemSolutionRequest {
  operationId?: string;
  language: Language;
  sourceCode: string;
}

export interface ProblemEvaluationChange {
  operationId: string;
  sequence: number;
  kind: string;
  state: 'SCOPING' | 'PREPARING' | 'APPLYING' | 'CONFIRMING' | 'APPLIED' | 'FAILED';
  effective: boolean;
  rejudgeComplete: boolean;
  progressAvailable: boolean;
  total: number;
  completed: number;
  superseded: number;
  pending: number;
  error?: string;
  createdAt: string;
  updatedAt: string;
}
export type AiProblemGenerationStatus =
  | 'DRAFT_REVIEW'
  | 'QUEUED'
  | 'GENERATING'
  | 'VALIDATING'
  | 'REVIEW_REQUIRED'
  | 'PUBLISHED'
  | 'UNCERTAIN'
  | 'FAILED'
  | 'EXPIRED';

export type AiProblemGenerationStage =
  | 'REQUEST_CHECK'
  | 'CONTENT_DESIGN'
  | 'STATEMENT_CHECK'
  | 'SOLUTION_CHECK'
  | 'CORRECTNESS_CHECK'
  | 'INPUT_VALIDATION'
  | 'TEST_DATA_CHECK'
  | 'DIFFERENTIAL_CHECK'
  | 'REVIEW_PREPARATION'
  | 'PUBLICATION'
  | 'FAILED'
  | string;

export interface AiProblemGenerationProgress {
  completed: number;
  total: number;
}

export interface AiProblemGenerationSample {
  index?: number;
  inputData: string;
  outputData: string;
}

export interface AiProblemGenerationPreview {
  approvedDraft?: boolean;
  timeLimitMs?: number;
  memoryLimitMb?: number;
  casePurposes?: { caseIndex: number; category: string; rationale: string }[];
  references?: { language: Language; sourceCode: string }[];
  algorithm?: string;
  proof?: string;
  title: string;
  statement?: string;
  description?: string;
  inputDescription?: string;
  outputDescription?: string;
  constraints?: string;
  samples: AiProblemGenerationSample[];
  complexity?: string | { time?: string; space?: string };
  validationSummary?: string | Record<string, unknown>;
  riskWarnings?: string[];
}

export interface CreateAiProblemGenerationRequest {
  topicHint: string;
  tagCodes?: string[];
  difficulty: 'EASY' | 'MEDIUM' | 'HARD';
  targetLanguages: AiGenerationLanguage[];
  testCaseCount: number;
  additionalRequirements?: string;
  seed?: number;
}

export interface AiProblemGenerationCreated {
  generationId: string;
  status: AiProblemGenerationStatus;
  requestedTestCount: number;
  createdAt: string;
}

export interface AiProblemStage {
  sequence: number;
  attempt: number;
  stage: string;
  status: 'STARTED' | 'PROGRESS' | 'FAILED' | 'COMPLETED' | 'REUSED' | 'CHANGES_REQUESTED';
  quality?: { round: number; completed: number; total: number } | null;
  repairTargets?: string[] | null;
  startedMs: number;
  durationMs: number;
  rule?: string | null;
  sample?: number | null;
  line?: number | null;
  expectedTokens?: number | null;
  actualTokens?: number | null;
}

export type GenerationSummary = Pick<AiProblemGeneration, 'generationId' | 'topicHint' | 'status' | 'createdAt'>;

export interface AiProblemGeneration {
  resumeCandidateCount?: number;
  retryFromTests?: boolean;
  stages?: AiProblemStage[];
  targetLanguages?: AiGenerationLanguage[];
  referenceLanguages?: AiGenerationLanguage[];
  generationId: string;
  execution?: AiTaskExecution | null;
  status: AiProblemGenerationStatus;
  stage: AiProblemGenerationStage;
  topicHint: string;
  difficulty: 'EASY' | 'MEDIUM' | 'HARD';
  requestedTestCount: number;
  progress?: AiProblemGenerationProgress;
  version?: string | number;
  currentVersion?: string | number;
  preview?: AiProblemGenerationPreview;
  validationSummary?: string | Record<string, unknown>;
  problemKey?: string;
  problemId?: number;
  validationReport?: string;
  errorMessage?: string;
  retryable?: boolean;
  createdAt: string;
  startedAt?: string;
  finishedAt?: string;
  expiresAt?: string;
}

export interface AiTaskExecution {
  rootGenerationId: string;
  parentGenerationId?: string;
  retryGenerationId?: string;
  manualRetries: number;
  maxManualRetries: number;
  dispatchAttempts: number;
  claimAttempts: number;
  specCalls: number;
  generationCalls: number;
  repairCalls: number;
  deadlineAt?: string;
  remainingMs: number;
  /** Server-computed elapsed time from one clock; survives refresh and clock skew. */
  elapsedMs?: number;
  retryReason?: string;
  lastRequestId?: string;
}

export interface RetryAiTaskRequest {
  confirmPossibleCharge: true;
  reason: string;
}

export interface ConfirmAiProblemGenerationPublicationRequest {
  version?: string | number;
  confirm: true;
}

export interface AiProblemGenerationPublicationResult {
  generationId: string;
  status: AiProblemGenerationStatus;
  problemKey?: string;
  problemId?: number;
  version?: string | number;
}


export type LeaderboardMatrixKind = 'FULL' | 'PLACEHOLDER';
export type LeaderboardCellResult = 'SOLVED' | 'WRONG_ATTEMPTS' | 'NOT_SUBMITTED' | 'JUDGE_FAILED';
export type ContestScoringMode = 'ICPC' | 'IOI';
export type ContestStatus = 'DRAFT' | 'PUBLISHED' | 'CANCELLED';
export type ContestPhase = 'UPCOMING' | 'RUNNING' | 'ENDED' | 'CANCELLED';

export interface ContestProblem {
  problemId: number;
  problemKey: string;
  title: string;
  orderIndex: number;
  score: number;
}

export interface ContestSummary {
  contestId: number;
  title: string;
  scoringMode: ContestScoringMode;
  status: ContestStatus;
  phase: ContestPhase;
  startAt: string;
  endAt: string;
  registrationStartAt: string;
  registrationEndAt: string;
  registered: boolean;
  registrationOpen: boolean;
}

export interface ContestDetail {
  contestId: number;
  title: string;
  description: string;
  scoringMode: ContestScoringMode;
  status: ContestStatus;
  phase: ContestPhase;
  startAt: string;
  endAt: string;
  registrationStartAt: string;
  registrationEndAt: string;
  registered: boolean;
  registrationOpen: boolean;
  problemsHidden: boolean;
  problems: ContestProblem[];
}

export interface ContestAdmin {
  operation?: ContestOperation | null;
  problemMetadataAvailable?: boolean;
  contestId: number;
  title: string;
  description: string;
  scoringMode: ContestScoringMode;
  status: ContestStatus;
  phase: ContestPhase;
  startAt: string;
  endAt: string;
  registrationStartAt: string;
  registrationEndAt: string;
  freezeAt?: string;
  createdBy: number;
  createdAt: string;
  updatedAt: string;
  registrationCount: number;
  problemsPublic: boolean;
  problems: ContestProblem[];
}

export interface ContestOperation {
  operationId: string;
  version: number;
  kind: string;
  state: 'RESOLVING' | 'PREPARING' | 'APPLYING' | 'CONFIRMING' | 'ABORTING' | 'APPLIED' | 'FAILED';
  effective: boolean;
  error?: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface LeaderboardProblem {
  problemId?: number;
  orderIndex?: number;
  problemKey?: string;
  title?: string;
  score?: number;
}

export interface LeaderboardCell {
  problemId?: number;
  result: LeaderboardCellResult;
  solved: boolean;
  score: number | null;
  solveTimeMinutes: number | null;
  wrongAttempts: number;
  lastScoreAt?: string;
  pending: boolean;
}

export interface LeaderboardEntry {
  rowToken: string;
  rank: number;
  nickname: string;
  solvedCount: number;
  totalScore: number;
  penaltySeconds: number;
  cells: LeaderboardCell[];
}

export interface Leaderboard {
  contestId: number;
  contestTitle: string;
  scoringMode: ContestScoringMode;
  phase: ContestPhase;
  startAt: string;
  endAt: string;
  page: number;
  pageSize: number;
  totalParticipants: number;
  totalPages: number;
  stable: boolean;
  synchronizing?: boolean;
  sync?: {
    status: 'UP_TO_DATE' | 'CATCHING_UP' | 'REBUILDING' | 'UNAVAILABLE';
    generation: number;
    appliedSequence: number;
    sourceSequence: number | null;
    lagEvents: number | null;
    pendingCount: number | null;
    rejudgePending: number;
    checkedAt: string | null;
    lastEventAt: string | null;
  };
  matrixKind: LeaderboardMatrixKind;
  problems: LeaderboardProblem[];
  entries: LeaderboardEntry[];
}

export interface UpdateContestPublicationRequest {
  operationId?: string;
  problemsPublic: boolean;
}

export interface SaveContestRequest {
  operationId?: string;
  title: string;
  description: string;
  scoringMode: ContestScoringMode;
  startAt: string;
  endAt: string;
  registrationStartAt: string;
  registrationEndAt: string;
  freezeAt?: string | null;
  problemsPublic?: boolean | null;
  problems: { problemKey: string; score?: number }[];
}
export type CoachAction = 'HINT' | 'EXAMPLE' | 'RUN' | 'EXPLAIN';
export interface CoachEligibility {
  available: boolean;
  serverTimeMillis: number;
  reason?: string;
  sessionId?: string;
  providerDisclosure?: string | null;
}
export interface CoachSession {
  prediction?: string | null;
  runRequested?: boolean;
  id: string;
  submissionId: number | string;
  status: 'QUEUED' | 'RUNNING' | 'READY' | 'FAILED';
  message?: string;
  candidateId?: string;
  candidateInput?: string;
  actualOutput?: string;
  expectedOutput?: string;
  verified: boolean;
}
export interface CoachAssignmentInput {
  title: string;
  usernames: string[];
  problemIds: number[];
  startsAt: string;
  endsAt: string;
}
export interface CoachAssignment extends CoachAssignmentInput { id: number }
export interface StudentAssignment {
  id: number;
  title: string;
  startsAt: string;
  endsAt: string;
  problems: { problemKey: string; title: string }[];
}
