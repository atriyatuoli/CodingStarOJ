package com.example.coach;

import com.example.common.exception.BusinessException;
import com.example.common.web.auth.CurrentUser;
import com.example.common.web.auth.UserIdentityDirectory;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Clock;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
class CoachChat {
    private static final long DAY = 86_400_000;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final PracticeAccess practice;
    private final CoachRemote remote;
    private final UserIdentityDirectory users;
    private final CoachSettings settings;
    private final Clock clock;

    record Create(String problemKey, boolean consent, String providerDisclosure, String requestId) {
        Create(String key, boolean consent, String disclosure) { this(key, consent, disclosure, null); }
    }
    record Summary(String id, String problemKey, long expiresAt) {}
    record Preview(String statement, String providerDisclosure, String sourceCode) {}
    record Ask(String requestId, String question, boolean statement, Long submissionId, String snippet) {}
    record Turn(long seq, Ask ask, String status, String message, String idea, String goal, String mode) {
        String evidence() {
            return "提问" + (ask.statement() ? "、题面" : "")
                    + (ask.submissionId() != null ? "、提交 #" + ask.submissionId() : "")
                    + (ask.snippet() != null ? "、片段" : "");
        }
    }
    private record Session(long owner, long problem, String key, String disclosure) {}
    private record Work(String id, long owner, long seq) {}

    private String disclosure() {
        var policy = settings.getProviderDisclosure();
        if (policy == null || policy.isBlank()) throw denied();
        return policy;
    }

    private String source(CurrentUser user, long problem, Long submission) {
        if (submission == null) return null;
        var ref = remote.reference(submission, user.userId());
        if (ref == null || ref.problemId() != problem || ref.userId() != user.userId()
                || ref.sourceCode() == null || ref.sourceCode().isBlank()) throw denied();
        return ref.sourceCode();
    }

    Preview preview(CurrentUser user, String key, Long submission) {
        var topic = practice.check(user, key);
        return new Preview(topic.statement(), disclosure(), source(user, topic.problemId(), submission));
    }

    Summary create(CurrentUser user, Create request) {
        if (!request.consent() || !disclosure().equals(request.providerDisclosure())) throw denied();
        var topic = practice.check(user, request.problemKey());
        var summary = new Summary(UUID.randomUUID().toString(), request.problemKey(), clock.millis() + 7 * DAY);
        var intent = request.requestId();
        if (intent != null && !intent.matches("[a-zA-Z0-9_-]{1,64}"))
            throw new BusinessException(400, "无效请求标识");
        return tx.execute(status -> {
            lock();
            if (intent != null) {
                var old = db.query("""
                        SELECT c.* FROM oj_coach_chat_receipt r JOIN oj_coach_chat c ON c.id=r.chat_id
                        WHERE r.user_id=? AND r.request_id=?
                        """, (r,i) -> new Summary(r.getString("id"),r.getString("problem_key"),r.getLong("expires_at")),
                        user.userId(), intent);
                if (!old.isEmpty()) {
                    var prior = old.getFirst();
                    var session = owned(user, prior.id());
                    if (!prior.problemKey().equals(request.problemKey()) || session.problem() != topic.problemId()
                            || !session.disclosure().equals(request.providerDisclosure()))
                        throw new BusinessException(409, "创建请求冲突");
                    return prior;
                }
            }
            if (count("SELECT COUNT(*) FROM oj_coach_chat WHERE user_id=?", user.userId()) >= 100)
                throw new BusinessException(429, "请先删除旧会话");
            db.update("INSERT INTO oj_coach_chat(id,user_id,problem_id,problem_key,disclosure,expires_at) VALUES (?,?,?,?,?,?)",
                    summary.id(), user.userId(), topic.problemId(), summary.problemKey(), request.providerDisclosure(), summary.expiresAt());
            if (intent != null)
                db.update("INSERT INTO oj_coach_chat_receipt(user_id,request_id,chat_id) VALUES (?,?,?)",
                        user.userId(),intent,summary.id());
            return summary;
        });
    }

    List<Summary> list(CurrentUser user) {
        return db.query("SELECT id,problem_key,expires_at FROM oj_coach_chat WHERE user_id=? AND expires_at>? ORDER BY expires_at DESC,id",
                (r,i) -> new Summary(r.getString(1), r.getString(2), r.getLong(3)), user.userId(), clock.millis());
    }

    private Session owned(CurrentUser user, String id) {
        if (user == null) throw denied();
        return db.query("SELECT user_id,problem_id,problem_key,disclosure FROM oj_coach_chat WHERE user_id=? AND id=? AND expires_at>?",
                (r,i) -> new Session(r.getLong(1),r.getLong(2),r.getString(3),r.getString(4)),
                user.userId(),id,clock.millis()).stream().findFirst().orElseThrow(CoachChat::denied);
    }

    private Preview check(CurrentUser user, String id, Long submission) {
        var session = owned(user, id);
        if (!session.disclosure().equals(disclosure())) throw denied();
        var topic = practice.check(user, session.key());
        if (topic.problemId() != session.problem()) throw denied();
        var code = source(user, session.problem(), submission);
        owned(user, id);
        return new Preview(topic.statement(), session.disclosure(), code);
    }

    List<Turn> read(CurrentUser user, String id) {
        check(user, id, null);
        return turns(id);
    }

    String phase(CurrentUser user, String id) {
        owned(user, id);
        return db.query("SELECT status FROM oj_coach_turn WHERE chat_id=? ORDER BY seq DESC LIMIT 1",
                (r,i) -> r.getString(1), id).stream().findFirst().orElseThrow(CoachChat::denied);
    }

    private List<Turn> turns(String id) {
        return db.query("SELECT * FROM oj_coach_turn WHERE chat_id=? ORDER BY seq",
                (r,i) -> new Turn(r.getLong("seq"), new Ask(r.getString("request_id"),r.getString("question"),
                        r.getBoolean("statement_ref"),r.getObject("submission_id", Long.class),r.getString("snippet")),
                        r.getString("status"),r.getString("message"),r.getString("idea"),r.getString("goal"),r.getString("answer_mode")), id);
    }

    void delete(CurrentUser user, String id) {
        db.update("DELETE FROM oj_coach_chat WHERE id=? AND user_id=?", id, user.userId());
    }

    private void lock() {
        db.queryForObject("SELECT id FROM oj_coach_lock WHERE id=1 FOR UPDATE", Integer.class);
    }

    private long count(String sql, Object... args) {
        return db.queryForObject(sql, Long.class, args);
    }

    void ask(CurrentUser user, String id, Ask request) {
        if (request.requestId() == null || !request.requestId().matches("[a-zA-Z0-9_-]{1,64}")
                || request.question() == null || request.question().isBlank() || request.question().length() > 2000
                || request.snippet() != null && request.snippet().length() > 4000)
            throw new BusinessException(400, "请检查问题和代码长度");
        check(user, id, request.submissionId());
        tx.executeWithoutResult(status -> {
            lock();
            owned(user, id);
            var history = turns(id);
            for (var turn : history) {
                if (request.equals(turn.ask())) return;
                if (request.requestId().equals(turn.ask().requestId()) || List.of("RUNNING","QUEUED").contains(turn.status()))
                    throw new BusinessException(409, "请求冲突，请刷新会话");
            }
            long now = clock.millis();
            if (history.size() >= Math.min(64, settings.getSessionLimit())
                    || count("SELECT COUNT(*) FROM oj_coach_chat_usage WHERE created_at>?", now-DAY) >= settings.getDailyTotalLimit()
                    || count("SELECT COUNT(*) FROM oj_coach_chat_usage WHERE user_id=? AND created_at>?", user.userId(),now-DAY)
                    >= settings.getDailyUserLimit()) throw new BusinessException(429, "提问次数已达上限");
            db.update("INSERT INTO oj_coach_chat_usage(user_id,created_at) VALUES (?,?)", user.userId(),now);
            db.update("""
                    INSERT INTO oj_coach_turn(chat_id,request_id,question,statement_ref,submission_id,snippet,status,deadline)
                    VALUES (?,?,?,?,?,?,'QUEUED',?)
                    """,id,request.requestId(),request.question(),request.statement(),request.submissionId(),request.snippet(),now+300000);
        });
    }

    private Work claim() {
        lock();
        if (count("SELECT COUNT(*) FROM oj_coach_turn WHERE status='RUNNING'") >= settings.getMaxConcurrent()) return null;
        var task = db.query("""
                SELECT t.chat_id,c.user_id,t.seq FROM oj_coach_turn t JOIN oj_coach_chat c ON c.id=t.chat_id
                WHERE t.status='QUEUED' AND t.deadline>? ORDER BY t.seq LIMIT 1 FOR UPDATE
                """, (r,i) -> new Work(r.getString(1),r.getLong(2),r.getLong(3)), clock.millis()).stream().findFirst();
        task.ifPresent(w -> db.update("UPDATE oj_coach_turn SET status='RUNNING' WHERE seq=?", w.seq()));
        return task.orElse(null);
    }

    @Scheduled(fixedDelayString="${coach.poll-ms:1000}")
    void process() {
        if (!settings.isEnabled()) return;
        var task = tx.execute(status -> claim());
        if (task == null) return;
        try {
            var history = turns(task.id());
            var claimed = history.stream().filter(t -> t.seq() == task.seq() && "RUNNING".equals(t.status())).findFirst();
            if (claimed.isEmpty()) return;
            var ask = claimed.get().ask();
            var memory = history.stream().filter(t -> t.seq() < task.seq() && "DONE".equals(t.status()))
                    .map(t -> new CoachRemote.History(t.ask().question(),t.message(),t.idea(),t.goal(),t.evidence())).toList();
            var input = check(users.findIdentity(task.owner()), task.id(), ask.submissionId());
            if (count("SELECT COUNT(*) FROM oj_coach_turn WHERE chat_id=? AND seq=? AND status='RUNNING' AND deadline>?",
                    task.id(),task.seq(),clock.millis()) != 1) return;
            var answer = remote.chat(task.id() + "_" + task.seq(), new CoachRemote.ChatRequest(ask.question(),
                    ask.statement() ? input.statement() : null, input.sourceCode(), ask.snippet(), memory));
            if (answer.message() == null || answer.message().isBlank() || answer.message().length() > 2000
                    || answer.idea() == null || answer.goal() == null) throw denied();
            check(users.findIdentity(task.owner()), task.id(), ask.submissionId());
            db.update("""
                    UPDATE oj_coach_turn SET status='DONE',message=?,idea=?,goal=?,answer_mode=?
                    WHERE seq=? AND status='RUNNING' AND deadline>?
                    """, answer.message(),answer.idea(),answer.goal(),answer.mode(),task.seq(),clock.millis());
        } catch (RuntimeException unavailable) {
            db.update("UPDATE oj_coach_turn SET status='FAILED' WHERE seq=? AND status='RUNNING'",task.seq());
        }
    }

    @Scheduled(fixedDelayString="${coach.cleanup-ms:30000}")
    void maintain() {
        long now = clock.millis();
        db.update("UPDATE oj_coach_turn SET status='FAILED' WHERE status IN ('QUEUED','RUNNING') AND deadline<=?", now);
        db.update("DELETE FROM oj_coach_chat WHERE expires_at<=?",now);
        db.update("DELETE FROM oj_coach_chat_usage WHERE created_at<=?",now-DAY);
    }

    private static BusinessException denied() { return new BusinessException(403, "会话或引用不可用，请核对授权和题目"); }
}
