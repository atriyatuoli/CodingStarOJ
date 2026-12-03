package com.example.contest.coordination.contest;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.pojo.entity.ContestEntity;
import com.example.pojo.entity.ContestProblemEntity;
import com.example.pojo.vo.ContestOperationVO;
import com.example.common.problem.ProblemUseDirectory;
import com.example.pojo.dto.ProblemUseCommand;
import com.example.pojo.vo.ProblemUseReceipt;
import com.example.contest.mapper.ContestMapper;
import com.example.contest.mapper.ContestProblemMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/** Persists local intent before any problem-owner command. */
@Service
@RequiredArgsConstructor
@Slf4j
public class ContestChangeCoordinator {
    @Value("${contest.operations.lease-seconds:60}")
    private int leaseSeconds = 60;
    @Value("${problem-service.timeout-ms:15000}")
    private int dependencyTimeoutMs = 15000;
    private final JdbcTemplate db;
    private final PlatformTransactionManager transactions;
    private final ContestMapper contests;
    private final ContestProblemMapper links;
    private final ObjectMapper json;
    private final Clock clock;
    private final ProblemUseDirectory problemUses;
    private final com.example.common.problem.ProblemCatalogDirectory catalog;

    @jakarta.annotation.PostConstruct
    void validateLease() {
        if (leaseSeconds * 1000L <= dependencyTimeoutMs + 5000L) {
            throw new IllegalStateException("Contest operation lease must exceed the problem HTTP timeout by five seconds");
        }
    }

    public ContestOperationVO accept(String kind, String requestId, String requestHash,
                                     ContestChangeSnapshot expected, ContestChangeSnapshot target) {
        String id = operationId(requestId);
        try {
            return new TransactionTemplate(transactions).execute(ignored ->
                    acceptLocked(kind, id, requestHash, expected, target));
        } catch (org.springframework.dao.DuplicateKeyException conflict) {
            ContestOperationVO receipt = replay(id, expected.contest().getId(), requestHash);
            if (receipt != null) return receipt;
            throw new BusinessException(409, "OPERATION_ID_CONFLICT");
        }
    }

    private String operationId(String requestId) {
        String id = requestId == null ? UUID.randomUUID().toString() : requestId;
        if (!id.matches(ProblemUseCommand.OPERATION_ID_PATTERN)) throw new BusinessException(400, "INVALID_OPERATION_ID");
        return id;
    }

    private ContestOperationVO acceptLocked(String kind, String id, String requestHash,
                                            ContestChangeSnapshot expected, ContestChangeSnapshot target) {
        Long contestId = expected.contest().getId();
        if (contests.lockById(contestId) == null) throw new BusinessException(404, "CONTEST_NOT_FOUND");
        ContestOperationVO replay = replay(id, contestId, requestHash);
        if (replay != null) return replay;
        ContestOperationVO previous = latest(contestId);
        if (previous != null && previous.pending()) throw new BusinessException(409, "CONTEST_OPERATION_IN_PROGRESS");
        ContestChangeSnapshot current = snapshot(contestId);
        if (!json.writeValueAsString(current).equals(json.writeValueAsString(expected))) {
            throw new BusinessException(409, "CONTEST_CHANGED");
        }
        if (kind.equals("PUBLISH") && !now().isBefore(target.contest().getStartAt())) {
            throw new BusinessException(409, "CONTEST_START_TIME_ELAPSED");
        }
        LocalDateTime now = now();
        db.update("""
                INSERT INTO oj_contest_operation
                (id,contest_id,kind,request_hash,base_json,target_json,state,next_attempt_at,created_at,updated_at)
                VALUES (?,?,?,?,?,?,?,?,?,?)
                """, id, contestId, kind, requestHash, json.writeValueAsString(expected),
                json.writeValueAsString(target), target.requestedProblems() == null ? "PREPARING" : "RESOLVING", now, now, now);
        var ids = java.util.stream.Stream.concat(expected.problems().stream(), target.problems().stream())
                .map(ContestProblemEntity::getProblemId).distinct().sorted().toList();
        for (Long problemId : ids) db.update("INSERT INTO oj_contest_operation_problem VALUES (?,?)", id, problemId);
        return get(contestId, id);
    }

    public ContestChangeSnapshot snapshot(Long contestId) {
        return new ContestChangeSnapshot(contests.selectById(contestId), links.selectList(
                Wrappers.<ContestProblemEntity>lambdaQuery().eq(ContestProblemEntity::getContestId, contestId)
                        .orderByAsc(ContestProblemEntity::getOrderIndex)));
    }

    public record Created(Long contestId, ContestOperationVO operation) { }

    public Created create(ContestChangeSnapshot target, String requestId, String requestHash) {
        String id = operationId(requestId);
        try {
            return new TransactionTemplate(transactions).execute(ignored -> {
                Long replay = replayedContest(id, requestHash);
                if (replay != null) return new Created(replay, get(replay, id));
                contests.insert(target.contest());
                Long contestId = target.contest().getId();
                var operation = acceptLocked("CREATE", id, requestHash, snapshot(contestId), target);
                return new Created(contestId, operation);
            });
        } catch (org.springframework.dao.DuplicateKeyException conflict) {
            Long replay = replayedContest(id, requestHash);
            if (replay != null) return new Created(replay, get(replay, id));
            throw new BusinessException(409, "OPERATION_ID_CONFLICT");
        }
    }

    public Long replayedContest(String requestId, String requestHash) {
        if (requestId == null) return null;
        var rows = db.queryForList("SELECT contest_id,request_hash FROM oj_contest_operation WHERE id=?", requestId);
        if (rows.isEmpty()) return null;
        if (!requestHash.equals(rows.getFirst().get("request_hash"))) throw new BusinessException(409, "OPERATION_ID_CONFLICT");
        return ((Number) rows.getFirst().get("contest_id")).longValue();
    }

    public ContestOperationVO replay(String id, Long contestId, String hash) {
        var found = db.query("SELECT * FROM oj_contest_operation WHERE id=?", view(), id);
        if (found.isEmpty()) return null;
        var row = db.queryForMap("SELECT contest_id,request_hash FROM oj_contest_operation WHERE id=?", id);
        if (!contestId.equals(((Number) row.get("contest_id")).longValue()) || !hash.equals(row.get("request_hash"))) {
            throw new BusinessException(409, "OPERATION_ID_CONFLICT");
        }
        return found.getFirst();
    }

    public ContestOperationVO latest(Long contestId) {
        var rows = db.query("SELECT * FROM oj_contest_operation WHERE contest_id=? ORDER BY sequence_id DESC LIMIT 1", view(), contestId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public ContestOperationVO get(Long contestId, String operationId) {
        var rows = db.query("SELECT * FROM oj_contest_operation WHERE contest_id=? AND id=?", view(), contestId, operationId);
        if (rows.isEmpty()) throw new BusinessException(404, "CONTEST_OPERATION_NOT_FOUND");
        return rows.getFirst();
    }

    public String requestHash(String kind, Object request, Long actor) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((kind + ":" + actor + ":" + json.writeValueAsString(request)).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }

    /** Idempotent manual nudge; the same operation also resumes automatically in the relay. */
    public ContestOperationVO resume(Long contestId, String operationId) {
        get(contestId, operationId);
        db.update("UPDATE oj_contest_operation SET next_attempt_at=? WHERE id=? AND (lease_until IS NULL OR lease_until<=?)",
                now(), operationId, now());
        progress(operationId);
        return get(contestId, operationId);
    }

    public void runDue() {
        var ids = db.queryForList("""
                SELECT id FROM oj_contest_operation WHERE state NOT IN ('APPLIED','FAILED')
                AND next_attempt_at<=? AND (lease_until IS NULL OR lease_until<=?) ORDER BY sequence_id LIMIT 10
                """, String.class, now(), now());
        ids.forEach(this::progress);
    }

    private void progress(String id) {
        for (int step = 0; step < 4; step++) {
            String owner = UUID.randomUUID().toString();
            LocalDateTime now = now();
            if (db.update("""
                    UPDATE oj_contest_operation SET lease_owner=?,lease_until=?,fencing_token=fencing_token+1
                    WHERE id=? AND state NOT IN ('APPLIED','FAILED') AND next_attempt_at<=?
                      AND (lease_until IS NULL OR lease_until<=?)
                    """, owner, now.plusSeconds(leaseSeconds), id, now, now) != 1) return;
            Operation operation = row(id);
            if (!owner.equals(operation.owner())) return;
            try {
                boolean advanced;
                if (operation.state().equals("RESOLVING")) {
                    advanced = resolve(operation);
                } else if (operation.state().equals("APPLYING")) {
                    advanced = apply(operation);
                } else {
                    // Each command is made after claim committed, never while holding a local row lock.
                    var target = json.readValue(operation.target(), ContestChangeSnapshot.class);
                    if (operation.state().equals("PREPARING") && operation.kind().equals("PUBLISH")
                            && !now().isBefore(target.contest().getStartAt())) {
                        advanced = transition(operation, "ABORTING", "CONTEST_START_TIME_ELAPSED");
                    } else {
                        var command = new ProblemUseCommand(operation.id(), operation.version(), target.contest().getStatus(),
                                target.contest().getEndAt(), operation.kind().equals("PUBLISH") ? ProblemUseCommand.Requirement.PUBLISHABLE
                                    : target.contest().getStatus().equals("DRAFT") ? ProblemUseCommand.Requirement.USABLE : ProblemUseCommand.Requirement.NONE,
                                Boolean.TRUE.equals(target.contest().getProblemsPublic()),
                                target.problems().stream().map(ContestProblemEntity::getProblemId).toList());
                        ProblemUseReceipt receipt = switch (operation.state()) {
                            case "PREPARING" -> problemUses.prepare(operation.contestId(), command);
                            case "CONFIRMING" -> problemUses.commit(operation.contestId(), command);
                            case "ABORTING" -> problemUses.abort(operation.contestId(), command);
                            default -> throw new IllegalStateException("Unknown contest operation state");
                        };
                        if (receipt == null || !operation.id().equals(receipt.operationId())
                                || operation.version() != receipt.version()) throw new BusinessException(503, "PROBLEM_USE_UNAVAILABLE");
                        advanced = switch (operation.state()) {
                            case "PREPARING" -> switch (receipt.outcome()) {
                                case PREPARED -> transition(operation, "APPLYING", null);
                                case REJECTED -> transition(operation, "ABORTING", "CONTEST_PROBLEM_NOT_READY");
                                default -> throw new BusinessException(503, "PROBLEM_USE_PROTOCOL_ERROR");
                            };
                            case "CONFIRMING" -> {
                                if (receipt.outcome() != ProblemUseReceipt.Outcome.COMMITTED) throw new BusinessException(503, "PROBLEM_USE_PROTOCOL_ERROR");
                                yield transition(operation, "APPLIED", null);
                            }
                            case "ABORTING" -> {
                                if (receipt.outcome() != ProblemUseReceipt.Outcome.ABORTED) throw new BusinessException(503, "PROBLEM_USE_PROTOCOL_ERROR");
                                yield transition(operation, "FAILED", operation.error());
                            }
                            default -> false;
                        };
                    }
                }
                if (!advanced) return;
            } catch (Exception failure) {
                log.warn("Contest operation deferred: operation={}, contest={}, version={}, phase={}, failure={}",
                        id, operation.contestId(), operation.version(), operation.state(), failure.getClass().getSimpleName());
                db.update("""
                        UPDATE oj_contest_operation SET lease_owner=NULL,lease_until=NULL,attempts=attempts+1,
                          next_attempt_at=?,last_error=COALESCE(last_error,'DEPENDENCY_UNAVAILABLE'),updated_at=?
                        WHERE id=? AND lease_owner=? AND fencing_token=? AND lease_until>?
                        """, now().plusSeconds(Math.min(60, 1L << Math.min(operation.attempts(), 6))), now(),
                        id, operation.owner(), operation.fence(), now());
                return;
            }
        }
    }

    private boolean apply(Operation operation) {
        return Boolean.TRUE.equals(new TransactionTemplate(transactions).execute(ignored -> {
            if (contests.lockById(operation.contestId()) == null) throw new BusinessException(503, "CONTEST_NOT_FOUND");
            if (!owns(operation)) return false;
            var target = json.readValue(operation.target(), ContestChangeSnapshot.class);
            if (!json.writeValueAsString(snapshot(operation.contestId())).equals(operation.base())) {
                return transition(operation, "ABORTING", "CONTEST_CHANGED");
            }
            if (operation.kind().equals("PUBLISH") && !now().isBefore(target.contest().getStartAt())) {
                return transition(operation, "ABORTING", "CONTEST_START_TIME_ELAPSED");
            }
            var base = json.readValue(operation.base(), ContestChangeSnapshot.class).contest();
            if (operation.kind().equals("CANCEL") && !now().isBefore(base.getStartAt())) {
                return transition(operation,"ABORTING","CONTEST_ALREADY_STARTED");
            }
            if (operation.kind().equals("UPDATE") && base.getStatus().equals("PUBLISHED")
                    && target.contest().getEndAt().isAfter(base.getEndAt()) && !now().isBefore(base.getEndAt())) {
                return transition(operation,"ABORTING","END_AT_NOT_EXTENDABLE");
            }
            target.contest().setUpdatedAt(now());
            if (contests.updateById(target.contest()) != 1) throw new BusinessException(503, "CONTEST_WRITE_UNAVAILABLE");
            links.delete(Wrappers.<ContestProblemEntity>lambdaQuery().eq(ContestProblemEntity::getContestId, operation.contestId()));
            for (var link : target.problems()) {
                link.setId(null); link.setContestId(operation.contestId()); link.setUpdatedAt(now());
                if (link.getCreatedAt() == null) link.setCreatedAt(now());
                links.insert(link);
            }
            return db.update("""
                    UPDATE oj_contest_operation SET state='CONFIRMING',effective_at=?,updated_at=?,last_error=NULL,
                      lease_owner=NULL,lease_until=NULL,next_attempt_at=? WHERE id=? AND lease_owner=? AND fencing_token=?
                    """, now(), now(), now(), operation.id(), operation.owner(), operation.fence()) == 1;
        }));
    }

    private boolean resolve(Operation operation) {
        var target = json.readValue(operation.target(), ContestChangeSnapshot.class);
        List<ContestProblemEntity> resolved = new java.util.ArrayList<>(target.problems());
        var remaining = target.requestedProblems();
        try {
            // Persist one lookup per lease, so a long problem list resumes from its last receipt.
            if (!remaining.isEmpty()) {
                var choice = remaining.getFirst();
                var readiness = catalog.readiness(choice.getProblemKey());
                if (readiness == null || readiness.facts() == null
                        || !choice.getProblemKey().equals(readiness.facts().problemKey())) throw new BusinessException(503,"PROBLEM_FACTS_UNAVAILABLE");
                if (!readiness.usable()) throw new BusinessException(409,"CONTEST_PROBLEM_NOT_READY");
                var link = new ContestProblemEntity();
                link.setContestId(operation.contestId()); link.setProblemId(readiness.facts().problemId());
                link.setOrderIndex(resolved.size() + 1); link.setScore(choice.getScore());
                resolved.add(link);
            }
        } catch (BusinessException failure) {
            if (failure.getCode() == 404 || failure.getCode() == 409) return transition(operation, "ABORTING", "CONTEST_PROBLEM_NOT_READY");
            throw failure;
        }
        return Boolean.TRUE.equals(new TransactionTemplate(transactions).execute(ignored -> {
            if (!owns(operation)) return false;
            var next = remaining.isEmpty() ? List.<com.example.pojo.dto.ContestProblemInputDTO>of() : remaining.subList(1, remaining.size());
            db.update("UPDATE oj_contest_operation SET target_json=? WHERE id=?", json.writeValueAsString(
                    new ContestChangeSnapshot(target.contest(), resolved, next.isEmpty() ? null : next)), operation.id());
            var existing = db.queryForList("SELECT problem_id FROM oj_contest_operation_problem WHERE operation_id=?", Long.class, operation.id());
            for (Long id : resolved.stream().map(ContestProblemEntity::getProblemId).distinct().toList()) {
                if (!existing.contains(id)) db.update("INSERT INTO oj_contest_operation_problem VALUES (?,?)", operation.id(), id);
            }
            boolean advanced = transition(operation, next.isEmpty() ? "PREPARING" : "RESOLVING", null);
            if (!advanced) ignored.setRollbackOnly();
            return advanced;
        }));
    }

    private boolean transition(Operation operation, String state, String error) {
        boolean changed = db.update("""
                UPDATE oj_contest_operation SET state=?,last_error=?,updated_at=?,next_attempt_at=?,lease_owner=NULL,lease_until=NULL
                WHERE id=? AND state=? AND lease_owner=? AND fencing_token=? AND lease_until>?
                """, state, error, now(), now(), operation.id(), operation.state(), operation.owner(), operation.fence(), now()) == 1;
        if (changed) log.info("Contest operation advanced: operation={}, contest={}, version={}, phase={}, error={}",
                operation.id(), operation.contestId(), operation.version(), state, error);
        return changed;
    }

    private boolean owns(Operation operation) {
        var found = db.query("SELECT id FROM oj_contest_operation WHERE id=? AND state=? AND lease_owner=? AND fencing_token=? AND lease_until>? FOR UPDATE",
                (row, index) -> row.getString(1), operation.id(), operation.state(), operation.owner(), operation.fence(), now());
        return !found.isEmpty();
    }

    private Operation row(String id) {
        return db.queryForObject("SELECT * FROM oj_contest_operation WHERE id=?", (row, index) ->
                new Operation(row.getString("id"), row.getLong("contest_id"), row.getLong("sequence_id"), row.getString("kind"),
                        row.getString("state"), row.getString("base_json"), row.getString("target_json"), row.getString("lease_owner"),
                        row.getLong("fencing_token"), row.getInt("attempts"), row.getString("last_error")), id);
    }

    private record Operation(String id, Long contestId, long version, String kind, String state, String base,
                             String target, String owner, long fence, int attempts, String error) { }

    private RowMapper<ContestOperationVO> view() {
        return (row, index) -> new ContestOperationVO(row.getString("id"), row.getLong("sequence_id"), row.getString("kind"),
                row.getString("state"), row.getTimestamp("effective_at") != null, row.getString("last_error"),
                row.getTimestamp("created_at").toLocalDateTime(), row.getTimestamp("updated_at").toLocalDateTime());
    }

    private LocalDateTime now() { return LocalDateTime.now(clock); }
}
