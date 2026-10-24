package com.example.server.coordination;

import com.example.common.contest.ContestFactsDirectory;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.common.exception.BusinessException;
import com.example.pojo.submission.RejudgeTerminalCommand;
import com.example.server.mapper.ContestRejudgeOutboxMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.UUID;

/** Saves the fixed handoff in the caller's metadata transaction, without an HTTP callback. */
@Service
@RequiredArgsConstructor
public class ContestRejudgeBridge {
    private final ContestRejudgeOutboxMapper outbox;
    private final ProblemEvaluationDirectory evaluations;
    private final ContestFactsDirectory contests;
    private final ObjectMapper mapper;

    @Transactional
    public void enqueue(Long problemId,List<Long> contestIds) {
        if (contestIds.isEmpty()) return;
        var facts=evaluations.getFactsById(problemId);
        var fixed=evaluations.capture(facts.problemKey());
        if (!problemId.equals(fixed.data().problem().problemId())) throw new BusinessException(409,"REJUDGE_PROBLEM_MISMATCH");
        for (Long contestId:contestIds) {
            var scoring=contests.scoringContext(contestId,problemId);
            String id=UUID.randomUUID().toString();
            if (outbox.insert(id,contestId,problemId,"{}")!=1) {
                throw new BusinessException(503,"REJUDGE_HANDOFF_UNAVAILABLE");
            }
            long sequence=outbox.sequence(id);
            var command=new RejudgeTerminalCommand(id,contestId,problemId,
                    fixed.evaluationVersion(),scoring.scoringMode(),scoring.problemScore(),sequence);
            if (sequence<=0 || outbox.payload(id,mapper.writeValueAsString(command))!=1) {
                throw new BusinessException(503,"REJUDGE_HANDOFF_UNAVAILABLE");
            }
        }
    }

    public java.util.Map<Long,RejudgeHandoffState> states(Long contestId,List<Long> problemIds) {
        java.util.Map<Long,RejudgeHandoffState> result=new java.util.HashMap<>();
        for(var batch:cn.hutool.core.collection.ListUtil.partition(problemIds.stream().distinct().toList(),200)) {
            var rows=outbox.states(contestId,batch);
            if(rows==null) throw new BusinessException(503,"REJUDGE_HANDOFF_UNAVAILABLE");
            for(var row:rows) {
                if(row==null || !batch.contains(row.problemId()) || result.putIfAbsent(row.problemId(),row)!=null) {
                    throw new BusinessException(503,"REJUDGE_HANDOFF_UNAVAILABLE");
                }
            }
        }
        return java.util.Map.copyOf(result);
    }
}
