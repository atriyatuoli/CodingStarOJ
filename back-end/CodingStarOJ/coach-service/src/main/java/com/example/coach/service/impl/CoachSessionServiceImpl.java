package com.example.coach.service.impl;

import com.example.coach.client.AssignmentAccess;
import com.example.coach.client.CoachRemote;
import com.example.coach.config.CoachSettings;
import com.example.coach.mapper.CoachExecutionMapper;
import com.example.coach.mapper.CoachSessionMapper;
import com.example.coach.mapper.CoachTaskMapper;
import com.example.coach.service.CoachSessionService;
import com.example.common.coach.CoachRunPermission;
import com.example.common.exception.BusinessException;
import com.example.common.web.auth.CurrentUser;
import com.example.common.web.auth.UserIdentityDirectory;
import com.example.pojo.entity.CoachSessionEntity;
import com.example.pojo.entity.CoachSessionTaskEntity;
import com.example.pojo.enums.CoachSessionAction;
import com.example.pojo.enums.UserRole;
import com.example.pojo.vo.CoachSessionAcceptedVO;
import com.example.pojo.vo.CoachSessionEligibilityVO;
import com.example.pojo.vo.CoachSessionVO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import static com.example.common.coach.DistancePractice.INPUTS;

@lombok.extern.slf4j.Slf4j
@Service
@RequiredArgsConstructor
public class CoachSessionServiceImpl implements CoachSessionService {
    private static final long RETENTION = Duration.ofDays(7).toMillis();
    private static final String FAILED = "本次操作未能确认结果。";
    private static final java.util.regex.Pattern NUMERIC_SAMPLE = java.util.regex.Pattern.compile(
            "(?m)^样例输入\n([0-9+., \\t\\n-]{1,1024})\n样例输出$");
    private final CoachSessionMapper sessions;
    private final CoachTaskMapper tasks;
    private final CoachExecutionMapper executions;
    private final TransactionTemplate transactions;
    private final AssignmentAccess assignments;
    private final CoachRemote remote;
    private final UserIdentityDirectory users;
    private final CoachSettings settings;
    private final Clock clock;

    private record Context(CoachRemote.Submission submission, String statement, boolean distance) {}

    @Override
    public CoachSessionEligibilityVO eligibility(CurrentUser user, long submission) {
        String sessionId = sessions.findActiveId(user.userId(), submission, clock.millis());
        try {
            context(user, submission, sessionId == null ? null : owned(user, sessionId));
            return new CoachSessionEligibilityVO(true, null, sessionId, settings.getProviderDisclosure(), clock.millis());
        } catch (BusinessException blocked) {
            return new CoachSessionEligibilityVO(false, blocked.getMessage(), sessionId, settings.getProviderDisclosure(), clock.millis());
        }
    }

    @Override
    public CoachSessionAcceptedVO create(CurrentUser user, long submission, boolean consent, String requestId, String providerDisclosure) {
        if (!consent) throw new BusinessException(400, "需要本人明确授权");
        long receiptExpiry = createExpiry(requestId);
        if (providerDisclosure == null || providerDisclosure.isBlank() || !providerDisclosure.equals(settings.getProviderDisclosure()))
            throw new BusinessException(409, "模型数据政策已更新，请重新确认授权");
        var context = context(user, submission, null);
        return transactions.execute(status -> {
            sessions.lockAdmission();
            if (receiptExpiry <= clock.millis()) throw new BusinessException(409, "创建请求已过期，请重新授权");
            if (!providerDisclosure.equals(settings.getProviderDisclosure()))
                throw new BusinessException(409, "模型数据政策已更新，请重新确认授权");
            long now = clock.millis();
            sessions.deleteExpiredForSubmission(user.userId(), submission, now);
            String existing = sessions.findActiveId(user.userId(), submission, now);
            String hash = cn.hutool.crypto.digest.DigestUtil.sha256Hex(user.userId() + ":" + submission + ":" + requestId);
            String receipt = sessions.findReceipt(hash);
            if (receipt != null && !receipt.equals(existing))
                throw new BusinessException(409, "该请求对应的会话已结束");
            if (existing != null) {
                var current = owned(user, existing);
                if (!providerDisclosure.equals(current.consentDisclosure()))
                    throw new BusinessException(403, "模型数据政策已更新，请删除旧会话并重新授权");
                // The assignment policy was checked in context() before taking the admission lock.
                checkSubmission(user, current, context.submission());
                if (receipt == null) sessions.rememberCreate(hash, existing, receiptExpiry);
                var diagnosis = tasks.findDiagnosisId(existing);
                if (diagnosis == null) throw unavailable();
                return new CoachSessionAcceptedVO(existing, diagnosis);
            }
            String id = UUID.randomUUID().toString();
            var facts = context.submission();
            sessions.create(id, user.userId(), submission, facts.problemId(), facts.evaluationVersion(),
                    providerDisclosure, now, now + RETENTION);
            sessions.rememberCreate(hash, id, receiptExpiry);
            return enqueue(user.userId(), submission, id, "DIAGNOSE", requestId, null);
        });
    }

    private long createExpiry(String requestId) {
        if (requestId == null || !requestId.matches("[0-9]{13}_[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}"))
            throw new BusinessException(400, "无效的创建请求标识");
        long issuedAt = Long.parseLong(requestId.substring(0, 13));
        long now = clock.millis();
        if (issuedAt > now || issuedAt + RETENTION <= now)
            throw new BusinessException(409, "创建请求已过期，请重新授权");
        return issuedAt + RETENTION;
    }

    @Override
    public CoachSessionVO read(CurrentUser user, String id) {
        var current = owned(user, id);
        context(user, current.submissionId(), current);
        return view(owned(user, id));
    }

    @Override
    public void predict(CurrentUser user, String id, String candidateId, String prediction) {
        if (prediction == null || prediction.length() > 512 || candidateId == null)
            throw new BusinessException(400, "请检查预测和候选输入");
        var session = owned(user, id);
        context(user, session.submissionId(), session);
        transactions.executeWithoutResult(status -> {
            sessions.lockAdmission();
            var view = owned(user, id);
            if (!candidateId.equals(view.candidateId()) || !List.of("READY", "FAILED").contains(view.status())
                    || view.runRequested())
                throw new BusinessException(409, "候选已变更或运行，请刷新");
            sessions.savePrediction(id, candidateId, prediction);
        });
    }

    @Override
    public CoachSessionAcceptedVO action(CurrentUser user, String id, CoachSessionAction action, String requestId, String candidateId) {
        if (action == null) throw new BusinessException(400, "请选择教练操作");
        requestKey(requestId);
        var session = owned(user, id);
        context(user, session.submissionId(), session);
        return transactions.execute(status -> {
            sessions.lockAdmission();
            var view = owned(user, id);
            var prior = tasks.findRequest(id, requestId);
            if (prior != null) {
                if (!action.name().equals(prior.action()) || !Objects.equals(candidateId, prior.candidateId()))
                    throw new BusinessException(409, "同一请求标识已用于其他操作");
                return new CoachSessionAcceptedVO(id, prior.id());
            }
            if (List.of("QUEUED", "RUNNING").contains(view.status())) throw new BusinessException(409, "请等待当前操作结束");
            if (action == CoachSessionAction.RUN && (candidateId == null || !candidateId.equals(view.candidateId())))
                throw new BusinessException(409, "请重新查看当前候选输入");
            if (action == CoachSessionAction.EXAMPLE && view.candidateId() != null && view.candidateId().startsWith("dist")
                    && !view.runRequested()) throw new BusinessException(409, "请先运行当前例子");
            if (action == CoachSessionAction.EXPLAIN && !view.verified()) throw new BusinessException(409, "需要先验证输出差异");
            if (action == CoachSessionAction.RUN) {
                var existingRun = tasks.firstRunId(id, candidateId);
                if (existingRun != null) return new CoachSessionAcceptedVO(id, existingRun);
            }
            var accepted = enqueue(user.userId(), view.submissionId(), id, action.name(), requestId, candidateId);
            sessions.queue(id);
            return accepted;
        });
    }

    @Override
    public void delete(CurrentUser user, String id) {
        transactions.executeWithoutResult(status -> {
            sessions.lockAdmission();
            sessions.deleteOwned(user.userId(), id);
            tasks.cancelPending(user.userId(), id);
        });
    }

    private CoachSessionAcceptedVO enqueue(long user, long submission, String session, String action, String request, String candidate) {
        long since = clock.millis() - Duration.ofDays(1).toMillis();
        if (tasks.userCountSince(user, since) >= settings.getDailyUserLimit()
                || tasks.totalCountSince(since) >= settings.getDailyTotalLimit()
                || tasks.sessionCount(session) >= settings.getSessionLimit()) {
            log.info("coach.admission outcome=quota_denied");
            throw new BusinessException(429, "教练使用次数已达上限");
        }
        String task = UUID.randomUUID().toString();
        tasks.enqueue(task, session, user, submission, request, action, candidate, clock.millis());
        return new CoachSessionAcceptedVO(session, task);
    }

    private static void requestKey(String key) {
        if (key == null || !key.matches("[a-zA-Z0-9_-]{1,64}")) throw new BusinessException(400, "无效的请求标识");
    }

    private Context context(CurrentUser user, long submission, CoachSessionEntity session) {
        requirePolicy(user, session);
        var facts = remote.submission(submission, user.userId());
        checkSubmission(user, session, facts);
        if (assignments.restricted(user.userId(), facts.problemId()))
            throw new BusinessException(403, "这道题是进行中的作业，请独立完成。");
        var statement = remote.statement(facts.problemId(), user.userId());
        if (statement == null || statement.text() == null || statement.text().isBlank()) throw unavailable();
        boolean distance = facts.evaluationVersion() != null && !facts.evaluationVersion().isBlank()
                && facts.evaluationVersion().equals(statement.distanceVersion());
        return new Context(facts, statement.text(), distance);
    }

    private void requirePolicy(CurrentUser user, CoachSessionEntity session) {
        if (!settings.isEnabled()) throw new BusinessException(403, "学生教练当前未启用");
        String disclosure = settings.getProviderDisclosure();
        if (disclosure == null || disclosure.isBlank()) throw new BusinessException(403, "模型服务商和数据政策尚未配置");
        if (session != null && !disclosure.equals(session.consentDisclosure()))
            throw new BusinessException(403, "模型数据政策已更新，请删除旧会话并重新授权");
        if (user == null || user.role() != UserRole.STUDENT || (!settings.getPilotUserIds().isEmpty()
                && !settings.getPilotUserIds().contains(user.userId()))) throw unavailable();
    }

    @Override
    public CoachRunPermission permission(UUID taskId) {
        var pending = liveRun(taskId);
        var user = users.findIdentity(pending.userId());
        requirePolicy(user, pending);
        if (user.userId() != pending.userId() || assignments.restricted(pending.userId(), pending.problemId()))
            throw unavailable();
        // Both identity and assignment lookups may outlive a withdrawal or deadline.
        var session = liveRun(taskId);
        requirePolicy(user, session);
        return CoachRunPermission.forInput(taskId, session.userId(), session.submissionId(), session.problemId(),
                session.evaluationVersion(), session.candidateInput());
    }

    private CoachSessionEntity liveRun(UUID taskId) {
        var current = sessions.findLiveRun(taskId.toString(), clock.millis());
        if (current == null) throw unavailable();
        return current;
    }

    private static void checkSubmission(CurrentUser user, CoachSessionEntity session, CoachRemote.Submission facts) {
        if (facts == null || facts.userId() != user.userId() || facts.problemId() <= 0
                || facts.sourceCode() == null || facts.language() == null
                || (session != null && (session.problemId() != facts.problemId() || !Objects.equals(session.evaluationVersion(), facts.evaluationVersion()))))
            throw unavailable();
    }

    private CoachSessionEntity owned(CurrentUser user, String id) {
        return session(id, user.userId());
    }

    private CoachSessionEntity session(String id, Long owner) {
        var entity = sessions.findSession(id, owner, clock.millis());
        if (entity == null) throw new BusinessException(404, "会话不存在或已到期");
        return entity;
    }

    private static CoachSessionVO view(CoachSessionEntity row) {
        return new CoachSessionVO(row.id(), row.submissionId(), row.status(), row.message(), row.candidateId(),
                row.candidateInput(), row.actualOutput(), row.expectedOutput(), row.verified(),
                row.prediction(), row.runRequested());
    }

    private static BusinessException unavailable() { return new BusinessException(403, "当前提交无法使用教练"); }

    @Override
    public boolean processOne() {
        CoachSessionTaskEntity task = transactions.execute(status -> claim());
        if (task == null) return false;
        long started = System.nanoTime();
        try {
            var current = session(task.sessionId(), null);
            var user = users.findIdentity(current.userId());
            var input = context(user, current.submissionId(), current);
            owned(user, task.sessionId());
            long executionStart = System.nanoTime();
            var outcome = perform(task, current, input);
            var result = outcome.view();
            long deliveryStart = System.nanoTime();
            var delivery = context(users.findIdentity(current.userId()), current.submissionId(), current);
            if (input.distance() && !delivery.distance()) throw unavailable();
            boolean delivered = Boolean.TRUE.equals(transactions.execute(status -> {
                if (tasks.finishBeforeDeadline(task.id(), clock.millis()) == 0) return false;
                if (sessions.deliver(result, clock.millis()) == 0) {
                    tasks.cancelDelivery(task.id());
                    executions.closePending(task.id(), clock.millis(), "CANCELLED");
                    return false;
                }
                var usage = outcome.usage();
                boolean cloud = usage != null && Boolean.TRUE.equals(usage.ollamaCloud());
                String digest = usage != null && usage.effective()
                        ? cn.hutool.crypto.digest.DigestUtil.sha256Hex(task.sessionId() + ":" + result.message()
                            + ":" + result.candidateInput()) : null;
                boolean effective = digest != null && executions.countByAnswer(digest) == 0;
                executions.complete(task.id(), clock.millis(), cloud ? "OLLAMA_CLOUD" : "LOCAL_FREE", cloud ? null : 0L,
                        usage == null ? null : usage.model(), usage == null ? null : usage.inputTokens(),
                        usage == null ? null : usage.outputTokens(), effective, digest);
                executions.recordMetrics(task.id(), runOutcome(task, result), elapsedMillis(started, executionStart),
                        elapsedMillis(executionStart, deliveryStart), elapsedMillis(deliveryStart, System.nanoTime()));
                return true;
            }));
            log.info("coach.task action={} task={} outcome={} durationMs={}", task.action(), task.id(),
                    delivered ? "completed" : "suppressed",
                    java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));
        } catch (RuntimeException failed) {
            transactions.executeWithoutResult(status -> fail(task.id(), task.sessionId(), reason(failed)));
            log.warn("coach.task action={} task={} outcome=failed cause={} durationMs={}", task.action(), task.id(),
                    failed.getClass().getSimpleName(),
                    java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));
        }
        return true;
    }

    private static long elapsedMillis(long start, long end) {
        return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(end - start);
    }

    private static String runOutcome(CoachSessionTaskEntity task, CoachSessionVO result) {
        if (!"RUN".equals(task.action())) return null;
        if (result.verified()) return "verified_counterexample";
        if (result.actualOutput() == null) return "runtime_error";
        return result.expectedOutput() == null ? "self_test" : "compared_equal";
    }

    private CoachSessionTaskEntity claim() {
        sessions.lockAdmission();
        if (!settings.isEnabled() || tasks.runningCount() >= settings.getMaxConcurrent()) return null;
        var task = tasks.nextReceived(clock.millis());
        if (task == null) return null;
        long now = clock.millis();
        tasks.markRunning(task.id(), now + Duration.ofMinutes(5).toMillis());
        sessions.markRunning(task.sessionId());
        executions.begin(task.id(), now);
        return task;
    }

    private record Outcome(CoachSessionVO view, CoachRemote.Usage usage) {}

    private Outcome perform(CoachSessionTaskEntity task, CoachSessionEntity session, Context input) {
        CoachRemote.Usage usage = null;
        var previous = view(session);
        String message, candidate = previous.candidateInput(), candidateId = previous.candidateId();
        String actual = previous.actualOutput(), expected = previous.expectedOutput();
        boolean verified = previous.verified();
        String sample = task.action().equals("EXAMPLE") && actual != null && expected == null
                ? differentSample(input.statement(), candidate) : null;
        if ("RUN".equals(task.action())) {
            if (candidate == null || !Objects.equals(candidateId, task.candidateId())) throw unavailable();
            if (candidateId.startsWith("dist") && !input.distance()) throw unavailable();
            var result = remote.verify(task.id(), session.problemId(), previous.submissionId(), session.userId(), candidate);
            actual = result.actualOutput();
            expected = result.expectedOutput();
            verified = result.verified() && actual != null && expected != null;
            message = result.message();
            if (actual != null && expected != null) {
                message += " " + followUp(previous.prediction(), expected, verified);
                if (candidateId.startsWith("dist2") && !verified && matchedEarlier(task.sessionId(),1))
                    message += " 前两组都一致，仍无法排除只检查首尾间距的做法。再取一例试试。";
                if (candidateId.startsWith("dist3") && verified && "2".equals(actual.strip()) && "1".equals(expected.strip())) {
                    if (matchedEarlier(task.sessionId(),2)) message += " 前两组一致的判断需要修正。";
                    message += " 三个间距是 2、1、2。只看首尾会漏掉中间的一对，但其他错误也可能得到 2。你会怎样修正原来的解释？";
                }
            }
        } else if (input.distance() && task.action().equals("DIAGNOSE")) {
            message = "先标出全局最小值的位置。点击“给我一个自测例子”，预测距离后再运行。";
        } else if (input.distance() && task.action().equals("EXAMPLE")) {
            int index = (int) (tasks.completedDistanceRuns(task.sessionId()) % INPUTS.size());
            candidate = INPUTS.get(index);
            candidateId = "dist" + (index+1) + "-" + UUID.randomUUID().toString().substring(6);
            message = "第 " + (index+1) + " 组。哪些下标可以配对？先手算最短距离。";
            actual = null;
            expected = null;
            verified = false;
        } else if (sample != null) {
            // This is only a suggestion. The problem service must still verify the bound version.
            candidate = sample;
            candidateId = UUID.randomUUID().toString();
            message = "上次只看到了你的程序输出。这次用题面样例，先按题意手算应有的输出，再确认运行。";
            actual = null;
            verified = false;
        } else {
            boolean explain = task.action().equals("EXPLAIN");
            if (explain && !verified) throw unavailable();
            var reply = remote.step(task.id(), new CoachRemote.Step(task.action(), input.statement(), input.submission().sourceCode(),
                    input.submission().language(), previous.message(), explain ? candidate : null, explain ? actual : null, explain ? expected : null));
            usage = reply.usage();
            message = reply.message();
            if ("EXAMPLE".equals(task.action())) {
                candidate = reply.candidateInput();
                if (candidate != null && (candidate.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 1024
                        || candidate.lines().count() > 16)) throw unavailable();
                candidateId = candidate == null ? null : UUID.randomUUID().toString();
                actual = null;
                expected = null;
                verified = false;
            } else if (reply.candidateInput() != null) throw unavailable();
        }
        if (message == null || message.isBlank()) throw unavailable();
        return new Outcome(new CoachSessionVO(previous.id(), previous.submissionId(), "READY", message, candidateId, candidate, actual, expected, verified, null, false), usage);
    }

    private static String differentSample(String statement, String previous) {
        var samples = NUMERIC_SAMPLE.matcher(statement.replace("\r\n", "\n"));
        while (samples.find()) {
            String sample = samples.group(1);
            if (!sample.isBlank() && !sample.equals(previous) && sample.lines().limit(17).count() <= 16)
                return sample;
        }
        return null;
    }

    private boolean matchedEarlier(String id, int rounds) {
        var outcomes = tasks.distanceOutcomes(id, rounds);
        return outcomes.size() == rounds && outcomes.stream().allMatch("compared_equal"::equals);
    }

    private String followUp(String prediction, String expected, boolean different) {
        if (prediction == null || prediction.isBlank())
            return different ? "尚不能区分题意和实现问题。你会怎样手算？" : "单例一致不能确认掌握。换个输入会怎样？";
        boolean correct = new com.example.common.judge.OutputComparator().matches(prediction, expected);
        if (!different) return correct ? "单例一致不能确认掌握。能换个例子检验吗？"
                : "程序与预期一致，预测不同。你能解释手算和程序的差别吗？";
        return correct ? "手算一致，先核对实现。程序在哪一步偏离了手算？"
                : "手算和程序都不同于预期。先核对题意和模型，尚不能区分理解、手算和实现问题。哪个条件需要重看？";
    }

    private String reason(RuntimeException failure) {
        if (!(failure instanceof BusinessException business)) return "UNCERTAIN";
        return switch (business.getCode()) {
            case 402 -> "BUDGET";
            case 403, 404 -> "DENIED";
            case 429 -> "BUSY";
            case 502 -> "INVALID";
            case 504 -> "TIMEOUT";
            default -> "UNCERTAIN";
        };
    }

    private void fail(String task, String session, String reason) {
        if (tasks.failRunning(task) > 0) {
            executions.closePending(task, clock.millis(), reason);
            sessions.markFailed(session, FAILED);
        }
    }

    @Override
    public void maintain() {
        transactions.executeWithoutResult(status -> {
            sessions.lockAdmission();
            long now = clock.millis();
            tasks.expiredRunning(now).forEach(task -> fail(task.id(), task.sessionId(), "UNCERTAIN"));
            sessions.deleteExpired(now);
            sessions.deleteExpiredReceipts(now);
            tasks.deleteExpired(now - RETENTION);
        });
    }
}
