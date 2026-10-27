package com.example.submission.service;

import com.example.common.exception.BusinessException;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.pojo.submission.RejudgeReceipt;
import com.example.pojo.submission.RejudgeTerminalCommand;
import com.example.submission.facts.SubmissionRejudgeCommands;
import com.example.submission.mapper.RejudgeRequestMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

import java.security.MessageDigest;
import java.util.HexFormat;

/** Inbox, round resets, result cleanup and durable tasks commit atomically. */
@Service
public class RejudgeRequestService {
    private final RejudgeRequestMapper requests;
    private final SubmissionRejudgeCommands rejudge;
    private final ProblemEvaluationDirectory evaluations;
    private final ObjectMapper mapper;
    private final TransactionTemplate transactions;
    private final org.springframework.jdbc.core.JdbcTemplate database;

    public RejudgeRequestService(RejudgeRequestMapper requests,SubmissionRejudgeCommands rejudge,
                                  ProblemEvaluationDirectory evaluations,ObjectMapper mapper,TransactionTemplate transactions,
                                  org.springframework.jdbc.core.JdbcTemplate database) {
        this.requests=requests; this.rejudge=rejudge; this.evaluations=evaluations; this.mapper=mapper;
        this.transactions=new TransactionTemplate(java.util.Objects.requireNonNull(transactions.getTransactionManager()));
        this.transactions.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.transactions.setTimeout(10);
        this.database=database;
    }

    public RejudgeReceipt apply(RejudgeTerminalCommand command) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Rejudge HTTP entry must not hold an enclosing transaction");
        }
        String hash;
        try { hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(mapper.writeValueAsBytes(command))); }
        catch (java.security.NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
        var existing=requests.find(command.requestId());
        if (existing!=null) {
            checkHash(hash,existing);
            if (existing.getCompletedAt()!=null) return receipt(existing);
        } else {
            // Validate an immutable owner version before opening the local transaction.
            var bound=evaluations.getEvaluation(command.evaluationVersion());
            if (!command.problemId().equals(bound.data().problem().problemId())) {
                throw new BusinessException(409,"REJUDGE_PROBLEM_MISMATCH");
            }
        }
        return transactions.execute(status -> advance(command,hash));
    }

    private RejudgeReceipt advance(RejudgeTerminalCommand command,String hash) {
        database.queryForList("SELECT id FROM oj_submission_admission WHERE id=1 FOR UPDATE");
        if (!database.queryForList("SELECT id FROM oj_submission_evaluation_change WHERE contest_id=? AND problem_id=? LIMIT 1",
                String.class,command.contestId(),command.problemId()).isEmpty()) {
            requests.insertPending(command.requestId(),hash);
            var stored=requests.lock(command.requestId());
            checkHash(hash,stored);
            if (stored.getCompletedAt()==null) requests.complete(command.requestId(),true);
            return new RejudgeReceipt(command.requestId(),RejudgeReceipt.Outcome.SUPERSEDED);
        }
        requests.createFence(command.contestId(),command.problemId());
        var fence=requests.lockFence(command.contestId(),command.problemId());
        requests.insertPending(command.requestId(),hash);
        var stored=requests.lock(command.requestId());
        if (stored==null || fence==null) throw new BusinessException(503,"REJUDGE_REQUEST_UNAVAILABLE");
        checkHash(hash,stored);
        if (stored.getCompletedAt()!=null) return receipt(stored);
        if (command.changeSequence()<fence.getChangeSequence()) {
            requests.complete(command.requestId(),true);
            return new RejudgeReceipt(command.requestId(),RejudgeReceipt.Outcome.SUPERSEDED);
        }
        if (command.changeSequence()==fence.getChangeSequence() && !command.requestId().equals(fence.getRequestId())) {
            throw new BusinessException(409,"REJUDGE_SEQUENCE_CONFLICT");
        }
        if (command.changeSequence()>fence.getChangeSequence()) {
            requests.advanceFence(command.contestId(),command.problemId(),command.changeSequence(),command.requestId());
        }
        long upper=stored.getLastSubmissionId()==null ? requests.highWater(command.contestId(),command.problemId()) : stored.getLastSubmissionId();
        if (stored.getLastSubmissionId()==null) requests.initializeRange(command.requestId(),upper);
        long cursor=stored.getCursorSubmissionId();
        long next=cursor>=upper ? upper : rejudge.resetTerminalBatch(command,cursor,upper);
        if (requests.progress(command.requestId(),next)!=1) throw new BusinessException(503,"REJUDGE_REQUEST_UNAVAILABLE");
        boolean done=next>=upper;
        if (done && requests.complete(command.requestId(),false)!=1) throw new BusinessException(503,"REJUDGE_REQUEST_UNAVAILABLE");
        return new RejudgeReceipt(command.requestId(),done ? RejudgeReceipt.Outcome.APPLIED : RejudgeReceipt.Outcome.PENDING);
    }

    private void checkHash(String hash,com.example.pojo.entity.SubmissionRejudgeRequestEntity row) {
        if (!hash.equals(row.getRequestHash())) throw new BusinessException(409,"REJUDGE_REQUEST_CONFLICT");
    }

    private RejudgeReceipt receipt(com.example.pojo.entity.SubmissionRejudgeRequestEntity row) {
        return new RejudgeReceipt(row.getId(),row.isSuperseded() ? RejudgeReceipt.Outcome.SUPERSEDED : RejudgeReceipt.Outcome.APPLIED);
    }
}
