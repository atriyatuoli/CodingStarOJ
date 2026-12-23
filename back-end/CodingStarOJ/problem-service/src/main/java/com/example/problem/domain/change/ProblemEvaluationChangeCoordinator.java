package com.example.problem.domain.change;

import com.example.common.contest.ContestFactsDirectory;
import com.example.common.exception.BusinessException;
import com.example.common.submission.SubmissionEvaluationChangesDirectory;
import com.example.pojo.submission.EvaluationChangeCommand;
import com.example.pojo.submission.EvaluationChangeReceipt;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.ProblemEvaluationChangeMapper;
import com.example.problem.mapper.ProblemEvaluationChangeMapper.Operation;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** No transaction crosses a participant call. A fenced short transaction records each receipt. */
@Service
@RequiredArgsConstructor
@Slf4j
public class ProblemEvaluationChangeCoordinator {
    private final ProblemEvaluationChangeMapper changes;
    private final PlatformTransactionManager manager;
    private final ContestFactsDirectory contests;
    private final SubmissionEvaluationChangesDirectory submissions;
    private final ProblemMapper problems;
    private final ProblemEvaluationPlanWriter writer;
    private final ObjectMapper json;
    private final Clock clock;

    public void runDue() {
        changes.due(now()).forEach(this::advance);
    }

    public void resume(String id) {
        changes.resume(id, now());
        advance(id);
    }

    private void advance(String id) {
        for (int step=0;step<4;step++) {
            String owner=UUID.randomUUID().toString();
            var claimedAt = now();
            if (changes.claim(id, owner, claimedAt, claimedAt.plusSeconds(60)) != 1) return;
            var op = changes.operation(id);
            if (op == null || !owner.equals(op.owner())) return;
            try {
                boolean moved=switch (op.state()) {
                    case "SCOPING" -> scope(op);
                    case "PREPARING" -> prepare(op);
                    case "APPLYING" -> apply(op);
                    case "CONFIRMING" -> confirm(op);
                    case "APPLIED" -> observe(op);
                    default -> throw new IllegalStateException("Unknown evaluation change phase");
                };
                if (!moved) return;
            } catch (Exception error) {
                long delay = Math.min(60, 1L << Math.min(op.attempts(), 6));
                changes.defer(op, now().plusSeconds(delay), now());
                log.warn("Evaluation change deferred: operation={}, problem={}, phase={}, failure={}",id,op.problemId(),op.state(),error.getClass().getSimpleName());
                return;
            }
        }
    }

    private boolean scope(Operation op) {
        Long contestId = changes.waitingContest(op.id());
        if (contestId == null) return transition(op, "PREPARING", () -> { });
        var scoring=contests.scoringContext(contestId,op.problemId());
        if (!contestId.equals(scoring.contestId()) || !op.problemId().equals(scoring.problemId())) throw new BusinessException(503,"CONTEST_SCOPE_UNAVAILABLE");
        String requestId=UUID.nameUUIDFromBytes((op.id()+":"+contestId).getBytes(StandardCharsets.UTF_8)).toString();
        var command=new EvaluationChangeCommand(requestId,contestId,op.problemId(),op.target(),scoring.scoringMode(),scoring.problemScore(),op.sequence());
        return transition(op, "SCOPING", () -> changes.saveCommand(op.id(), contestId, json.writeValueAsString(command)));
    }

    private boolean prepare(Operation op) {
        var command = readCommand(changes.nextToPrepare(op.id()));
        if (command == null) return transition(op, "APPLYING", () -> { });
        var receipt=submissions.prepare(command);
        validate(command,receipt,List.of("PREPARING","PREPARED"));
        return transition(op,"PREPARING",() -> saveReceipt(op,command,receipt,receipt.outcome().equals("PREPARED"),false));
    }

    private boolean apply(Operation op) {
        return transition(op,"CONFIRMING",() -> {
            writer.apply(op.problemId(),op.sequence(),op.base(),op.target(),json.readValue(op.plan(),EvaluationChangePlan.class));
            changes.markEffective(op.id(), now());
        });
    }

    private boolean confirm(Operation op) {
        if (op.cacheDirty()) writer.invalidateCaches();
        var command = readCommand(changes.nextToCommit(op.id()));
        if (command == null) return transition(op, "APPLIED", () -> changes.markCacheClean(op.id()));
        var receipt=submissions.commit(command);
        validate(command,receipt,List.of("COMMITTED"));
        return transition(op,"CONFIRMING",() -> {
            saveReceipt(op,command,receipt,true,true);
            changes.markCacheClean(op.id());
        });
    }

    private boolean observe(Operation op) {
        if (op.cacheDirty()) writer.invalidateCaches();
        var command = readCommand(changes.nextToObserve(op.id()));
        if (command == null) return transition(op, "APPLIED", () -> changes.markCacheClean(op.id()));
        var receipt=submissions.status(command);
        validate(command,receipt,List.of("COMMITTED"));
        return transition(op,"APPLIED",() -> {
            saveReceipt(op,command,receipt,true,true);
            changes.markCacheClean(op.id());
        });
    }

    private EvaluationChangeCommand readCommand(String payload) {
        if (payload == null) return null;
        var command = json.readValue(payload, EvaluationChangeCommand.class);
        if (command == null) throw new IllegalStateException("Missing evaluation change command");
        return command;
    }

    private void validate(EvaluationChangeCommand command,EvaluationChangeReceipt receipt,List<String> outcomes) {
        if (receipt==null || !command.requestId().equals(receipt.requestId()) || !outcomes.contains(receipt.outcome())
                || receipt.total()<0 || receipt.completed()<0 || receipt.superseded()<0 || receipt.pending()<0
                || receipt.total()!=receipt.completed()+receipt.superseded()+receipt.pending()) throw new BusinessException(503,"REJUDGE_RECEIPT_UNAVAILABLE");
    }

    private void saveReceipt(Operation op,EvaluationChangeCommand command,EvaluationChangeReceipt receipt,boolean prepared,boolean committed) {
        changes.saveReceipt(op.id(), command.contestId(), receipt, prepared, committed, now());
    }

    private boolean transition(Operation op,String next,Runnable localChange) {
        return Boolean.TRUE.equals(new TransactionTemplate(manager).execute(transaction -> {
            if (op.state().equals("APPLYING") && problems.lockById(op.problemId())==null) throw new BusinessException(503,"PROBLEM_NOT_FOUND");
            if (changes.lockLease(op, now()) == null) return false;
            localChange.run();
            var now = now();
            boolean updated = changes.transition(op, next, next.equals("APPLIED") ? now.plusSeconds(2) : now, now) == 1;
            if (!updated) transaction.setRollbackOnly();
            return updated;
        }));
    }

    private LocalDateTime now() { return LocalDateTime.now(clock); }
}
