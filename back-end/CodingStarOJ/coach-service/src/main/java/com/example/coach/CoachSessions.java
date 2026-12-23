package com.example.coach;

import com.example.common.exception.BusinessException;
import com.example.common.coach.CoachRunPermission;
import com.example.common.web.auth.CurrentUser;
import com.example.common.web.auth.UserIdentityDirectory;
import com.example.pojo.enums.UserRole;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import static com.example.common.coach.DistancePractice.INPUTS;

@lombok.extern.slf4j.Slf4j
@Service
@RequiredArgsConstructor
public class CoachSessions {
    private static final long RETENTION = Duration.ofDays(7).toMillis();
    private static final String FAILED = "本次操作未能确认结果。";
    private static final java.util.regex.Pattern NUMERIC_SAMPLE = java.util.regex.Pattern.compile(
            "(?m)^样例输入\n([0-9+., \\t\\n-]{1,1024})\n样例输出$");
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final CoachAssignments assignments;
    private final CoachRemote remote;
    private final UserIdentityDirectory users;
    private final CoachSettings settings;
    private final Clock clock;

    public record Accepted(String id, String taskId) {}
    public record Eligibility(boolean available, String reason, String sessionId, String providerDisclosure, long serverTimeMillis) {}
    public record View(String id, long submissionId, String status, String message, String candidateId,
                       String candidateInput, String actualOutput, String expectedOutput, boolean verified, String prediction, boolean runRequested) {}
    public enum Action { HINT, EXAMPLE, RUN, EXPLAIN }
    private record Session(long owner, long problem, String version, String disclosure, View view) {}
    private record Context(CoachRemote.Submission submission, String statement, boolean distance) {}
    private record Task(String id, String sessionId, String action, String candidateId) {}

    public Eligibility eligibility(CurrentUser user, long submission) {
        var ids = jdbc.queryForList("SELECT id FROM oj_coach_session WHERE user_id=? AND submission_id=? AND expires_at>?",
                String.class, user.userId(), submission, clock.millis());
        String sessionId = ids.isEmpty() ? null : ids.getFirst();
        try {
            if (sessionId == null) context(user, submission, null);
            else context(user, submission, owned(user, sessionId));
            return new Eligibility(true, null, sessionId, settings.getProviderDisclosure(), clock.millis());
        } catch (BusinessException blocked) {
            return new Eligibility(false, blocked.getMessage(), sessionId, settings.getProviderDisclosure(), clock.millis());
        }
    }

    public Accepted create(CurrentUser user, long submission, boolean consent, String requestId, String providerDisclosure) {
        if (!consent) throw new BusinessException(400, "需要本人明确授权");
        long receiptExpiry = createExpiry(requestId);
        if (providerDisclosure == null || providerDisclosure.isBlank() || !providerDisclosure.equals(settings.getProviderDisclosure()))
            throw new BusinessException(409, "模型数据政策已更新，请重新确认授权");
        var context = context(user, submission, null);
        return transactions.execute(status -> {
            serializeAdmission();
            if (receiptExpiry <= clock.millis()) throw new BusinessException(409, "创建请求已过期，请重新授权");
            if (!providerDisclosure.equals(settings.getProviderDisclosure()))
                throw new BusinessException(409, "模型数据政策已更新，请重新确认授权");
            jdbc.update("DELETE FROM oj_coach_session WHERE user_id=? AND submission_id=? AND expires_at<=?",
                    user.userId(), submission, clock.millis());
            var existing = jdbc.queryForList("SELECT id FROM oj_coach_session WHERE user_id=? AND submission_id=?",
                    String.class, user.userId(), submission);
            String hash = cn.hutool.crypto.digest.DigestUtil.sha256Hex(user.userId() + ":" + submission + ":" + requestId);
            var receipts = jdbc.queryForList("SELECT session_id FROM oj_coach_create_receipt WHERE request_hash=?", String.class, hash);
            if (!receipts.isEmpty() && !existing.equals(receipts))
                throw new BusinessException(409, "该请求对应的会话已结束");
            if (!existing.isEmpty()) {
                var current = owned(user, existing.getFirst());
                if (!providerDisclosure.equals(current.disclosure()))
                    throw new BusinessException(403, "模型数据政策已更新，请删除旧会话并重新授权");
                checkBinding(user, current, context.submission());
                if (receipts.isEmpty()) rememberCreate(hash, current.view().id(), receiptExpiry);
                return jdbc.queryForObject("SELECT id FROM oj_coach_task WHERE session_id=? AND action='DIAGNOSE'",
                        (r,n) -> new Accepted(current.view().id(),r.getString(1)),current.view().id());
            }
            String id = UUID.randomUUID().toString();
            var facts = context.submission();
            jdbc.update("""
                    INSERT INTO oj_coach_session(id,user_id,submission_id,problem_id,evaluation_version,consent_disclosure,consent_at,expires_at,status)
                    VALUES (?,?,?,?,?,?,?,?,'QUEUED')
                    """, id, user.userId(), submission, facts.problemId(), facts.evaluationVersion(), providerDisclosure, clock.millis(), clock.millis()+RETENTION);
            rememberCreate(hash, id, receiptExpiry);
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

    private void rememberCreate(String hash, String sessionId, long expiresAt) {
        jdbc.update("INSERT INTO oj_coach_create_receipt(request_hash,session_id,expires_at) VALUES (?,?,?)", hash, sessionId, expiresAt);
    }

    public View read(CurrentUser user, String id) {
        var current = owned(user,id);
        context(user, current.view().submissionId(), current);
        return owned(user,id).view();
    }

    public void predict(CurrentUser user, String id, String candidateId, String prediction) {
        if (prediction == null || prediction.length() > 512 || candidateId == null)
            throw new BusinessException(400, "请检查预测和候选输入");
        var session = owned(user,id);
        context(user, session.view().submissionId(), session);
        transactions.executeWithoutResult(status -> {
            serializeAdmission();
            var view = owned(user,id).view();
            if (!candidateId.equals(view.candidateId()) || !List.of("READY","FAILED").contains(view.status())
                    || view.runRequested())
                throw new BusinessException(409, "候选已变更或运行，请刷新");
            jdbc.update("""
                    INSERT INTO oj_coach_prediction(session_id,candidate_id,prediction) VALUES (?,?,?)
                    ON DUPLICATE KEY UPDATE prediction=?
                    """, id, candidateId, prediction, prediction);
        });
    }

    public Accepted action(CurrentUser user, String id, Action action, String requestId, String candidateId) {
        if (action == null) throw new BusinessException(400, "请选择教练操作");
        requestKey(requestId);
        var session = owned(user,id);
        context(user, session.view().submissionId(), session);
        return transactions.execute(status -> {
            serializeAdmission();
            var current = owned(user,id);
            var prior = jdbc.query("SELECT id,action,candidate_id FROM oj_coach_task WHERE session_id=? AND request_id=?",
                    (r,n) -> new Task(r.getString(1),id,r.getString(2),r.getString(3)), id,requestId);
            if (!prior.isEmpty()) {
                if (!action.name().equals(prior.getFirst().action()) || !Objects.equals(candidateId,prior.getFirst().candidateId())) throw new BusinessException(409, "同一请求标识已用于其他操作");
                return new Accepted(id,prior.getFirst().id());
            }
            var view = current.view();
            if (List.of("QUEUED","RUNNING").contains(view.status())) throw new BusinessException(409, "请等待当前操作结束");
            if (action == Action.RUN && (candidateId == null || !candidateId.equals(view.candidateId())))
                throw new BusinessException(409, "请重新查看当前候选输入");
            if (action == Action.EXAMPLE && view.candidateId() != null && view.candidateId().startsWith("dist")
                    && !view.runRequested()) throw new BusinessException(409, "请先运行当前例子");
            if (action == Action.EXPLAIN && !view.verified()) throw new BusinessException(409, "需要先验证输出差异");
            if (action == Action.RUN) {
                var existingRun = jdbc.queryForList("""
                        SELECT id FROM oj_coach_task WHERE session_id=? AND action='RUN'
                            AND candidate_id=? ORDER BY created_at LIMIT 1
                        """, String.class,id,candidateId);
                if (!existingRun.isEmpty()) return new Accepted(id,existingRun.getFirst());
            }
            var accepted = enqueue(user.userId(), view.submissionId(), id, action.name(), requestId, candidateId);
            jdbc.update("UPDATE oj_coach_session SET status='QUEUED' WHERE id=?",id);
            return accepted;
        });
    }

    public void delete(CurrentUser user, String id) {
        transactions.executeWithoutResult(status -> {
            serializeAdmission();
            jdbc.update("DELETE FROM oj_coach_session WHERE user_id=? AND id=?", user.userId(), id);
            jdbc.update("UPDATE oj_coach_task SET status='CANCELLED' WHERE user_id=? AND session_id=? AND status IN ('QUEUED','PUBLISHED','RECEIVED')",user.userId(), id);
        });
    }

    private Accepted enqueue(long user, long submission, String session, String action, String request, String candidate) {
        long since = clock.millis() - Duration.ofDays(1).toMillis();
        if (count("SELECT COUNT(*) FROM oj_coach_task WHERE user_id=? AND created_at>?",user,since) >= settings.getDailyUserLimit()
                || count("SELECT COUNT(*) FROM oj_coach_task WHERE created_at>?",since) >= settings.getDailyTotalLimit()
                || count("SELECT COUNT(*) FROM oj_coach_task WHERE session_id=?",session) >= settings.getSessionLimit()) {
            log.info("coach.admission outcome=quota_denied");
            throw new BusinessException(429, "教练使用次数已达上限");
        }
        String task = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO oj_coach_task(id,session_id,user_id,submission_id,request_id,action,candidate_id,status,created_at)
                VALUES (?,?,?,?,?,?,?,'QUEUED',?)
                """,task,session,user,submission,request,action,candidate,clock.millis());
        return new Accepted(session,task);
    }

    private void serializeAdmission() {
        jdbc.queryForObject("SELECT id FROM oj_coach_lock WHERE id=1 FOR UPDATE",Integer.class);
    }

    private long count(String sql,Object... args) {
        return jdbc.queryForObject(sql,Long.class,args);
    }

    private static void requestKey(String key) {
        if (key == null || !key.matches("[a-zA-Z0-9_-]{1,64}")) throw new BusinessException(400, "无效的请求标识");
    }

    private Context context(CurrentUser user, long submission, Session session) {
        requirePolicy(user, session);
        var facts = remote.submission(submission,user.userId());
        checkBinding(user, session, facts);
        var statement = remote.statement(facts.problemId(),user.userId());
        if (statement == null || statement.text() == null || statement.text().isBlank()) throw unavailable();
        boolean distance = facts.evaluationVersion() != null && !facts.evaluationVersion().isBlank()
                && facts.evaluationVersion().equals(statement.distanceVersion());
        return new Context(facts, statement.text(), distance);
    }

    private void requirePolicy(CurrentUser user, Session session) {
        if (!settings.isEnabled()) throw new BusinessException(403, "学生教练当前未启用");
        String disclosure = settings.getProviderDisclosure();
        if (disclosure == null || disclosure.isBlank()) throw new BusinessException(403,"模型服务商和数据政策尚未配置");
        if (session != null && !disclosure.equals(session.disclosure()))
            throw new BusinessException(403,"模型数据政策已更新，请删除旧会话并重新授权");
        if (user == null || user.role() != UserRole.STUDENT || (!settings.getPilotUserIds().isEmpty()
                && !settings.getPilotUserIds().contains(user.userId()))) throw unavailable();
    }

    public CoachRunPermission permission(UUID taskId) {
        var owner = liveRun(taskId).owner();
        var user = users.findIdentity(owner);
        // Identity lookup can block while a student withdraws consent or the deadline elapses.
        var session = liveRun(taskId);
        requirePolicy(user, session);
        if (user.userId() != session.owner() || assignments.restricted(session.owner(), session.problem(), clock.instant()))
            throw unavailable();
        return CoachRunPermission.forInput(taskId, session.owner(), session.view().submissionId(), session.problem(),
                session.version(), session.view().candidateInput());
    }

    private Session liveRun(UUID taskId) {
        long now = clock.millis();
        var rows = jdbc.query("""
                SELECT s.*, NULL AS prediction, TRUE AS run_requested FROM oj_coach_task t JOIN oj_coach_session s ON s.id=t.session_id
                WHERE t.id=? AND t.action='RUN' AND t.status='RUNNING' AND t.deadline>?
                  AND s.status='RUNNING' AND s.expires_at>? AND t.user_id=s.user_id
                  AND t.submission_id=s.submission_id AND t.candidate_id=s.candidate_id AND s.candidate_input IS NOT NULL
                """, (row, index) -> sessionRow(row), taskId.toString(), now, now);
        if (rows.isEmpty()) throw unavailable();
        return rows.getFirst();
    }

    private void checkBinding(CurrentUser user, Session session, CoachRemote.Submission facts) {
        if (facts == null || facts.userId() != user.userId() || facts.problemId() <= 0
                || facts.sourceCode() == null || facts.language() == null
                || (session != null && (session.problem() != facts.problemId() || !Objects.equals(session.version(),facts.evaluationVersion()))))
            throw unavailable();
        if (assignments.restricted(user.userId(), facts.problemId(), clock.instant()))
            throw new BusinessException(403, "当前作业限制使用教练");
    }

    private Session owned(CurrentUser user, String id) {
        return session(id,user.userId());
    }

    private Session session(String id, Long owner) {
        var rows = jdbc.query("""
                SELECT s.*,p.prediction, EXISTS (
                    SELECT 1 FROM oj_coach_task t WHERE t.session_id=s.id
                    AND t.action='RUN' AND t.candidate_id=s.candidate_id
                ) AS run_requested FROM oj_coach_session s LEFT JOIN oj_coach_prediction p
                ON s.id=p.session_id AND s.candidate_id=p.candidate_id
                WHERE s.id=? AND s.expires_at>? AND s.user_id=COALESCE(?,s.user_id)
                """,
                (r,n) -> sessionRow(r), id, clock.millis(),owner);
        if (rows.isEmpty()) throw new BusinessException(404, "会话不存在或已到期");
        return rows.getFirst();
    }

    private static Session sessionRow(ResultSet row) throws SQLException {
        return new Session(row.getLong("user_id"),row.getLong("problem_id"),row.getString("evaluation_version"),
                row.getString("consent_disclosure"),view(row));
    }

    private static View view(ResultSet r) throws SQLException {
        return new View(r.getString("id"),r.getLong("submission_id"),r.getString("status"),r.getString("message"),
                r.getString("candidate_id"),r.getString("candidate_input"),r.getString("actual_output"),
                r.getString("expected_output"),r.getBoolean("verified"),r.getString("prediction"),r.getBoolean("run_requested"));
    }

    private static BusinessException unavailable() { return new BusinessException(403, "当前提交无法使用教练"); }

    public boolean processOne() {
        Task task = transactions.execute(status -> claim());
        if (task == null) return false;
        long started = System.nanoTime();
        try {
            var current = session(task.sessionId(),null);
            var user = users.findIdentity(current.owner());
            var input = context(user, current.view().submissionId(),current);
            owned(user, task.sessionId());
            long executionStart = System.nanoTime();
            var outcome = perform(task,current,input);
            var result = outcome.view();
            long deliveryStart = System.nanoTime();
            var delivery = context(users.findIdentity(current.owner()), current.view().submissionId(), current);
            if (input.distance() && !delivery.distance()) throw unavailable();
            boolean delivered = Boolean.TRUE.equals(transactions.execute(status -> {
                if (jdbc.update("UPDATE oj_coach_task SET status='DONE' WHERE id=? AND status='RUNNING' AND deadline>?",
                        task.id(),clock.millis()) == 0) return false;
                int updated = jdbc.update("""
                        UPDATE oj_coach_session SET status='READY',message=?,candidate_id=?,candidate_input=?,
                        actual_output=?,expected_output=?,verified=? WHERE id=? AND expires_at>? AND status='RUNNING'
                        """,result.message(),result.candidateId(),result.candidateInput(),result.actualOutput(),
                        result.expectedOutput(),result.verified(),task.sessionId(),clock.millis());
                if (updated == 0) {
                    jdbc.update("UPDATE oj_coach_task SET status='CANCELLED' WHERE id=?", task.id());
                    closeExecution(task.id(), "CANCELLED");
                    return false;
                }
                var usage = outcome.usage();
                boolean cloud = usage != null && Boolean.TRUE.equals(usage.ollamaCloud());
                String digest = usage != null && usage.effective()
                        ? cn.hutool.crypto.digest.DigestUtil.sha256Hex(task.sessionId() + ":" + result.message()
                            + ":" + result.candidateInput()) : null;
                boolean effective = digest != null && count(
                        "SELECT COUNT(*) FROM oj_coach_execution WHERE answer_hash=?", digest) == 0;
                jdbc.update("""
                        UPDATE oj_coach_execution SET reason='DONE',finished_at=?,basis=?,actual_micro=?,
                            model=?,input_tokens=?,output_tokens=?,effective=?,answer_hash=? WHERE task_id=?
                        """, clock.millis(), cloud ? "OLLAMA_CLOUD" : "LOCAL_FREE", cloud ? null : 0L,
                        usage == null ? null : usage.model(),
                        usage == null ? null : usage.inputTokens(), usage == null ? null : usage.outputTokens(),
                        effective ? 1 : 0, digest, task.id());
                jdbc.update("""
                        INSERT INTO oj_coach_task_metric(task_id,run_outcome,access_ms,execution_ms,delivery_ms)
                        VALUES (?,?,?,?,?)
                        """, task.id(), runOutcome(task, result), elapsedMillis(started, executionStart),
                        elapsedMillis(executionStart, deliveryStart), elapsedMillis(deliveryStart, System.nanoTime()));
                return true;
            }));
            log.info("coach.task action={} task={} outcome={} durationMs={}",task.action(),task.id(),
                    delivered ? "completed" : "suppressed",
                    java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));
        } catch (RuntimeException failed) {
            transactions.executeWithoutResult(status -> fail(task.id(), task.sessionId(), reason(failed)));
            log.warn("coach.task action={} task={} outcome=failed cause={} durationMs={}",task.action(),task.id(),
                    failed.getClass().getSimpleName(),
                    java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));
        }
        return true;
    }

    private static long elapsedMillis(long start, long end) {
        return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(end - start);
    }

    private static String runOutcome(Task task, View result) {
        if (!"RUN".equals(task.action())) return null;
        if (result.verified()) return "verified_counterexample";
        if (result.actualOutput() == null) return "runtime_error";
        return result.expectedOutput() == null ? "self_test" : "compared_equal";
    }

    private Task claim() {
        serializeAdmission();
        if (!settings.isEnabled() || count("SELECT COUNT(*) FROM oj_coach_task WHERE status='RUNNING'") >= settings.getMaxConcurrent())
            return null;
        var rows = jdbc.query("""
                SELECT t.* FROM oj_coach_task t JOIN oj_coach_session s ON s.id=t.session_id
                WHERE t.status='RECEIVED' AND s.expires_at>? ORDER BY t.created_at,t.id LIMIT 1
                """,(r,n) -> new Task(r.getString("id"),r.getString("session_id"),r.getString("action"),
                r.getString("candidate_id")), clock.millis());
        if (rows.isEmpty()) return null;
        var task = rows.getFirst();
        jdbc.update("UPDATE oj_coach_task SET status='RUNNING',deadline=? WHERE id=?",clock.millis()+Duration.ofMinutes(5).toMillis(),task.id());
        jdbc.update("UPDATE oj_coach_session SET status='RUNNING' WHERE id=?",task.sessionId());
        jdbc.update("""
                INSERT INTO oj_coach_execution(task_id,started_at,protocol,basis,reason,reserved_micro)
                VALUES (?,?,'wa-v1','UNCONFIRMED','PENDING',0)
                """, task.id(), clock.millis());
        return task;
    }

    private record Outcome(View view, CoachRemote.Usage usage) {}

    private Outcome perform(Task task, Session session, Context input) {
        CoachRemote.Usage usage = null;
        var previous = session.view();
        String message, candidate = previous.candidateInput(), candidateId = previous.candidateId();
        String actual = previous.actualOutput(), expected = previous.expectedOutput();
        boolean verified = previous.verified();
        String sample = task.action().equals("EXAMPLE") && actual != null && expected == null
                ? differentSample(input.statement(), candidate) : null;
        if ("RUN".equals(task.action())) {
            if (candidate == null || !Objects.equals(candidateId, task.candidateId())) throw unavailable();
            if (candidateId.startsWith("dist") && !input.distance()) throw unavailable();
            var result = remote.verify(task.id(), session.problem(), previous.submissionId(),session.owner(),candidate);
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
            int index = (int)(count("""
                    SELECT COUNT(*) FROM oj_coach_task WHERE session_id=? AND action='RUN'
                    AND candidate_id LIKE 'dist%' AND status='DONE'
                    """,task.sessionId()) % INPUTS.size());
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
            var reply = remote.step(task.id(), new CoachRemote.Step(task.action(),input.statement(),input.submission().sourceCode(),
                    input.submission().language(),previous.message(),explain ? candidate : null,explain ? actual : null,explain ? expected : null));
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
        return new Outcome(new View(previous.id(),previous.submissionId(),"READY",message,candidateId,candidate,actual,expected,verified,null,false),usage);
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
        var outcomes = jdbc.queryForList("""
                SELECT m.run_outcome FROM oj_coach_task t JOIN oj_coach_task_metric m ON t.id=m.task_id
                WHERE t.session_id=? AND t.action='RUN' AND t.candidate_id LIKE 'dist%' AND t.status='DONE'
                ORDER BY t.created_at DESC, t.id DESC LIMIT ?
                """, String.class,id,rounds);
        return outcomes.size() == rounds && outcomes.stream().allMatch("compared_equal"::equals);
    }

    private String followUp(String prediction, String expected, boolean different) {
        if (prediction == null || prediction.isBlank())
            return different ? "尚不能区分题意和实现问题。你会怎样手算？" : "单例一致不能确认掌握。换个输入会怎样？";
        boolean correct = new com.example.common.judge.OutputComparator().matches(prediction,expected);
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

    private void closeExecution(String task, String reason) {
        jdbc.update("UPDATE oj_coach_execution SET finished_at=?,reason=? WHERE task_id=? AND reason='PENDING'",
                clock.millis(), reason, task);
    }

    private void fail(String task, String session, String reason) {
        if (jdbc.update("UPDATE oj_coach_task SET status='FAILED' WHERE id=? AND status='RUNNING'",task)>0) {
            closeExecution(task, reason);
            jdbc.update("""
                    UPDATE oj_coach_session SET status='FAILED',message=? WHERE id=? AND status='RUNNING'
                    """,FAILED, session);
        }
    }

    public void maintain() {
        transactions.executeWithoutResult(status -> {
            serializeAdmission();
            var expired = jdbc.query("SELECT id,session_id FROM oj_coach_task WHERE status='RUNNING' AND deadline<=?",
                    (r,n) -> List.of(r.getString(1),r.getString(2)),clock.millis());
            expired.forEach(task -> fail(task.getFirst(),task.getLast(),"UNCERTAIN"));
            jdbc.update("DELETE FROM oj_coach_session WHERE expires_at<=?", clock.millis());
            jdbc.update("DELETE FROM oj_coach_create_receipt WHERE expires_at<=?", clock.millis());
            jdbc.update("DELETE FROM oj_coach_task WHERE created_at<=?",clock.millis()-RETENTION);
        });
    }
}
