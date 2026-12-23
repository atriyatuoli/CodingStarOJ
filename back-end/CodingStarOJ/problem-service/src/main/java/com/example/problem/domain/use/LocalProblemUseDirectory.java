package com.example.problem.domain.use;

import com.example.common.exception.BusinessException;
import com.example.common.problem.ProblemUseDirectory;
import com.example.pojo.dto.ProblemUseCommand;
import com.example.pojo.vo.ProblemUseReceipt;
import com.example.pojo.vo.ProblemUseReceipt.Outcome;
import com.example.problem.domain.LocalProblemEvaluationDirectory;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.ProblemUseMapper;
import com.example.problem.mapper.ProblemUseMapper.Head;
import com.example.pojo.vo.ProblemEvaluationBarrierVO;
import cn.hutool.core.collection.ListUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

/** Transactions and locks belong exclusively to the problem owner; no remote call occurs here. */
@Service
@RequiredArgsConstructor
public class LocalProblemUseDirectory implements ProblemUseDirectory {
    private final ProblemUseMapper uses;
    private final ProblemMapper problems;
    private final PlatformTransactionManager transactions;
    private final LocalProblemEvaluationDirectory evaluations;
    private final ObjectMapper json;
    private final Clock clock;

    @Override
    public ProblemUseReceipt prepare(Long contestId, ProblemUseCommand command) {
        validate(command);
        var transaction = new TransactionTemplate(transactions);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return transaction.execute(ignored -> {
            String payload = json.writeValueAsString(command);
            Head head = register(contestId, command, payload);
            if (head.version() > command.version()) return receipt(command, Outcome.SUPERSEDED, null);
            if (head.version() == command.version()) {
                if (!head.operationId().equals(command.operationId()) || !head.payload().equals(payload)) {
                    throw new BusinessException(409, "PROBLEM_USE_COMMAND_CONFLICT");
                }
                if (!head.state().equals("NEW")) return receipt(command, Outcome.valueOf(head.state()), head.error());
            } else {
                if (head.state().equals("PREPARED")) throw new BusinessException(409, "PROBLEM_USE_IN_PROGRESS");
                uses.replaceHead(contestId, command, payload, now());
            }
            var previous = uses.problemIds(contestId);
            var union = java.util.stream.Stream.concat(previous.stream(), command.problemIds().stream()).distinct().sorted().toList();
            var present = new HashSet<Long>();
            for (Long id : union) {
                if (problems.lockById(id) != null) present.add(id);
            }
            union.forEach(this::requireNoEvaluationChange);
            String error = null;
            for (Long problemId : command.problemIds().stream().distinct().sorted().toList()) {
                if (command.requirement() == ProblemUseCommand.Requirement.NONE) continue;
                if (!present.contains(problemId)) {
                    error = "CONTEST_PROBLEM_NOT_READY";
                } else {
                    var ready = evaluations.checkForPublication(problemId);
                    if (!ready.usable() || (command.requirement() == ProblemUseCommand.Requirement.PUBLISHABLE && !ready.hiddenCasesReady())) {
                        error = "CONTEST_PROBLEM_NOT_READY";
                    }
                }
            }
            if (error != null) {
                uses.reject(contestId, error);
                return receipt(command, Outcome.REJECTED, error);
            }
            for (Long problemId : union) {
                uses.insertUse(contestId, problemId, command, "PENDING");
            }
            uses.recordState(contestId, Outcome.PREPARED.name(), now());
            return receipt(command, Outcome.PREPARED, null);
        });
    }

    private Head register(Long contestId, ProblemUseCommand command, String payload) {
        uses.register(contestId, command, payload, now());
        return uses.lockHead(contestId);
    }

    public void requireMetadataWritable(Long problemId) {
        try {
            requireNoEvaluationChange(problemId);
            if (!uses.lockMetadataBlockers(problemId, now()).isEmpty()) {
                throw new BusinessException(409, "该题仍被未结束的竞赛占用，样例、时限、内存与发布状态不可修改");
            }
        } catch (DataAccessException unavailable) {
            throw new BusinessException(503, "PROBLEM_USE_UNAVAILABLE");
        }
    }

    public void requireEvaluationWritable(Long problemId) {
        try {
            requireNoEvaluationChange(problemId);
            if (!uses.lockPendingUses(problemId).isEmpty()) throw new BusinessException(409,"PROBLEM_USE_IN_PROGRESS");
        } catch (DataAccessException unavailable) {
            throw new BusinessException(503, "PROBLEM_USE_UNAVAILABLE");
        }
    }

    private void requireNoEvaluationChange(Long problemId) {
        if (!uses.lockPendingChanges(problemId).isEmpty()) throw new BusinessException(409,"EVALUATION_CHANGE_IN_PROGRESS");
    }

    @Override
    public ProblemEvaluationBarrierVO evaluationBarrier(Long contestId) {
        if (contestId == null || contestId <= 0) throw new BusinessException(400, "INVALID_CONTEST_ID");
        return uses.evaluationBarrier(contestId);
    }

    public Set<Long> hiddenProblemIds(Collection<Long> problemIds) {
        try {
            var result = new HashSet<Long>();
            for (var batch : ListUtil.partition(problemIds.stream().distinct().toList(),200)) {
                result.addAll(uses.hiddenProblemIds(batch, now()));
            }
            return Set.copyOf(result);
        } catch (DataAccessException unavailable) {
            throw new BusinessException(503, "PROBLEM_USE_UNAVAILABLE");
        }
    }

    @Override
    public ProblemUseReceipt commit(Long contestId, ProblemUseCommand command) {
        return finish(contestId, command, false);
    }

    @Override
    public ProblemUseReceipt abort(Long contestId, ProblemUseCommand command) {
        return finish(contestId, command, true);
    }

    private ProblemUseReceipt finish(Long contestId, ProblemUseCommand command, boolean abort) {
        validate(command);
        return new TransactionTemplate(transactions).execute(ignored -> {
            String payload = json.writeValueAsString(command);
            Head head = register(contestId, command, payload);
            if (head.version() > command.version()) return receipt(command, Outcome.SUPERSEDED, null);
            if (head.version() < command.version()) {
                if (!abort || head.state().equals("PREPARED")) throw new BusinessException(409, "PROBLEM_USE_IN_PROGRESS");
                uses.replaceHead(contestId, command, payload, now());
                head = uses.lockHead(contestId);
            }
            if (!head.operationId().equals(command.operationId()) || !head.payload().equals(payload)) {
                throw new BusinessException(409, "PROBLEM_USE_COMMAND_CONFLICT");
            }
            if (head.state().equals("COMMITTED") || head.state().equals("ABORTED")) {
                return receipt(command, Outcome.valueOf(head.state()), head.error());
            }
            var ids = uses.problemIds(contestId);
            ids.forEach(problems::lockById);
            if (abort) {
                uses.deletePending(contestId, command.operationId());
            } else {
                if (!head.state().equals("PREPARED")) throw new BusinessException(409, "PROBLEM_USE_NOT_PREPARED");
                uses.deleteContestUses(contestId);
                for (Long id : command.problemIds()) {
                    uses.insertUse(contestId, id, command, "ACTIVE");
                }
            }
            Outcome outcome = abort ? Outcome.ABORTED : Outcome.COMMITTED;
            uses.recordState(contestId, outcome.name(), now());
            return receipt(command, outcome, null);
        });
    }

    private ProblemUseReceipt receipt(ProblemUseCommand command, Outcome outcome, String error) {
        return new ProblemUseReceipt(command.operationId(), command.version(), outcome, error);
    }

    private void validate(ProblemUseCommand command) {
        if (command == null || command.problemIds() == null || command.problemIds().size() > 200
                || command.problemIds().stream().anyMatch(id -> id == null || id <= 0)
                || command.problemIds().stream().distinct().count() != command.problemIds().size()
                || command.requirement() == null) throw new BusinessException(400,"INVALID_PROBLEM_USE_COMMAND");
    }

    private LocalDateTime now() { return LocalDateTime.now(clock); }
}
