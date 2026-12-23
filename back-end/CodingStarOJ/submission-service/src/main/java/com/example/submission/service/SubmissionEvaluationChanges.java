package com.example.submission.service;

import com.example.common.exception.BusinessException;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.enums.EvaluationScoringPolicy;
import com.example.pojo.submission.EvaluationChangeCommand;
import com.example.pojo.submission.EvaluationChangeReceipt;
import com.example.submission.dispatch.JudgeDispatchProperties;
import com.example.submission.leaderboard.LeaderboardEventStore;
import com.example.submission.mapper.JudgeTaskMapper;
import com.example.submission.mapper.SubmissionEvaluationChangeMapper;
import com.example.submission.mapper.SubmissionEvaluationChangeMapper.Change;
import com.example.submission.mapper.SubmissionEvaluationChangeMapper.Round;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.UUID;

/** Owner-only transactions. Immutable problem data is checked before opening a transaction. */
@Service
@RequiredArgsConstructor
public class SubmissionEvaluationChanges {
    private final SubmissionEvaluationChangeMapper changes;
    private final PlatformTransactionManager manager;
    private final ProblemEvaluationDirectory evaluations;
    private final JudgeTaskMapper tasks;
    private final JudgeDispatchProperties properties;
    private final ObjectMapper json;
    private final LeaderboardEventStore leaderboard;

    public EvaluationChangeReceipt prepare(EvaluationChangeCommand command) {
        if (changes.find(command.requestId()) == null) {
            var version = evaluations.getEvaluation(command.evaluationVersion());
            if (!command.problemId().equals(version.data().problem().problemId())) {
                throw new BusinessException(409, "REJUDGE_PROBLEM_MISMATCH");
            }
        }
        return transaction().execute(status -> {
            tasks.lockAdmission();
            var stored = changes.find(command.requestId());
            String payload = json.writeValueAsString(command);
            if (stored != null) checkPayload(stored, payload);
            var head = changes.latest(command.contestId(), command.problemId());
            if (head != null) {
                if (head.changeSequence() > command.changeSequence()) return superseded(command.requestId());
                if (head.changeSequence() == command.changeSequence() && !head.id().equals(command.requestId())) {
                    throw new BusinessException(409, "REJUDGE_SEQUENCE_CONFLICT");
                }
                if (head.changeSequence() < command.changeSequence() && !head.state().equals("ACTIVE")) {
                    throw new BusinessException(409, "REJUDGE_IN_PROGRESS");
                }
            }
            if (stored == null) {
                long upper = changes.highWater(command.contestId(), command.problemId());
                changes.create(command, payload, upper);
                stored = changes.find(command.requestId());
            }
            if ("PREPARING".equals(stored.state())) prepareBatch(command, stored);
            return receipt(command.requestId());
        });
    }

    private void prepareBatch(EvaluationChangeCommand command, Change stored) {
        int limit = properties.getBatchSize();
        var ids = changes.batch(stored, limit);
        // Follow the execution worker's task-before-submission order for every member.
        // Take the shared event-stream lock only after this complete batch is locked.
        var rounds = new ArrayList<Round>(ids.size());
        for (Long id : ids) {
            changes.lockTaskIds(id);
            rounds.add(changes.lockSubmission(id));
        }
        long cursor = stored.cursorSubmissionId();
        for (var row : rounds) {
            long next = row.rejudgeRound() + 1;
            changes.resetRound(row.id(), next, command.evaluationVersion(),
                    EvaluationScoringPolicy.forContest(command.scoringMode()).name(), command.problemScore());
            changes.retireTasks(row.id(), row.rejudgeRound());
            changes.clearCases(row.id());
            changes.addMember(command.requestId(), row.id(), next);
            leaderboard.append(row.id());
            cursor = row.id();
        }
        if (ids.size() < limit) cursor = stored.lastSubmissionId();
        changes.advance(command.requestId(), cursor, cursor >= stored.lastSubmissionId() ? "PREPARED" : "PREPARING");
    }

    public EvaluationChangeReceipt receipt(String requestId) {
        var row = requireChange(requestId);
        var progress = changes.progress(requestId);
        return new EvaluationChangeReceipt(requestId, row.state().equals("ACTIVE") ? "COMMITTED" : row.state(),
                progress.total(), progress.completed(), progress.superseded(),
                progress.total() - progress.completed() - progress.superseded());
    }

    public EvaluationChangeReceipt status(EvaluationChangeCommand command) {
        checkPayload(requireChange(command.requestId()), json.writeValueAsString(command));
        return receipt(command.requestId());
    }

    private Change requireChange(String requestId) {
        var change = changes.find(requestId);
        if (change == null) throw new BusinessException(404, "REJUDGE_REQUEST_NOT_FOUND");
        return change;
    }

    private static void checkPayload(Change stored, String payload) {
        if (!payload.equals(stored.commandJson())) throw new BusinessException(409, "REJUDGE_REQUEST_CONFLICT");
    }

    public EvaluationChangeReceipt commit(EvaluationChangeCommand command) {
        return transaction().execute(status -> {
            tasks.lockAdmission();
            var row = changes.find(command.requestId());
            if (row == null) throw new BusinessException(409, "REJUDGE_NOT_PREPARED");
            checkPayload(row, json.writeValueAsString(command));
            var head = changes.latest(command.contestId(), command.problemId());
            if (head != null && head.changeSequence() > command.changeSequence()) return superseded(command.requestId());
            if (row.state().equals("PREPARING")) throw new BusinessException(409, "REJUDGE_NOT_PREPARED");
            changes.markActive(command.requestId());
            activate(command.requestId());
            return receipt(command.requestId());
        });
    }

    /** Submission-owned recovery after commit does not depend on the source staying alive. */
    public void activateDue() {
        for (String id : changes.due(properties.getBatchSize())) {
            transaction().executeWithoutResult(status -> {
                tasks.lockAdmission();
                var row = requireChange(id);
                var head = changes.latest(row.contestId(), row.problemId());
                if (head != null && head.id().equals(id) && head.state().equals("ACTIVE")) activate(id);
            });
        }
    }

    /** Caller holds the admission lock, so a capture and an incoming prepare cannot cross unnoticed. */
    public void bindAdmission(SubmissionEntity submission) {
        if (submission.getContestId() == null) return;
        var row = changes.latest(submission.getContestId(), submission.getProblemId());
        if (row == null || row.changeSequence() < submission.getEvaluationCaptureSequence()) return;
        if (row.changeSequence() > submission.getEvaluationCaptureSequence()) {
            var command = json.readValue(row.commandJson(), EvaluationChangeCommand.class);
            submission.setEvaluationVersion(command.evaluationVersion());
        }
        // Admission owns scoring. An older DRAFT change must not overwrite later contest points.
        if (!row.state().equals("ACTIVE")) submission.setStatus("WAITING_REJUDGE");
    }

    public void recordAdmission(SubmissionEntity submission) {
        if (!"WAITING_REJUDGE".equals(submission.getStatus())) return;
        var head = changes.latest(submission.getContestId(), submission.getProblemId());
        if (head == null) throw new BusinessException(503, "REJUDGE_DISPATCH_UNAVAILABLE");
        changes.addMember(head.id(), submission.getId(), submission.getRejudgeRound());
    }

    private void activate(String requestId) {
        int available = properties.getMaxPending() - changes.lockPending(properties.getMaxPending()).size();
        if (available <= 0) return;
        for (var row : changes.lockWaiting(requestId, Math.min(available, properties.getBatchSize()))) {
            if (changes.queue(row.id(), row.rejudgeRound()) != 1
                    || tasks.insertPending(UUID.randomUUID().toString(), row.id(), row.rejudgeRound()) != 1) {
                throw new BusinessException(503, "REJUDGE_DISPATCH_UNAVAILABLE");
            }
        }
    }

    private EvaluationChangeReceipt superseded(String id) {
        if (changes.find(id) == null) return new EvaluationChangeReceipt(id, "SUPERSEDED", 0, 0, 0, 0);
        var current = receipt(id);
        return new EvaluationChangeReceipt(id, "SUPERSEDED", current.total(), current.completed(), current.superseded(), current.pending());
    }

    private TransactionTemplate transaction() {
        var transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setTimeout(10);
        return transaction;
    }
}
