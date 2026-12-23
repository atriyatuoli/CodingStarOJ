package com.example.problem.domain.change;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.ProblemSolutionEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.vo.ProblemEvaluationChangeVO;
import com.example.pojo.vo.ProblemEvaluationDataVO;
import com.example.problem.mapper.ProblemSolutionMapper;
import com.example.problem.domain.LocalProblemEvaluationDirectory;
import com.example.problem.domain.use.LocalProblemUseDirectory;
import lombok.RequiredArgsConstructor;
import com.example.problem.mapper.ProblemEvaluationChangeMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** A pending immutable version and its intent commit before any participant call. */
@Service
@RequiredArgsConstructor
public class ProblemEvaluationChanges {
    private final ProblemEvaluationChangeMapper changes;
    private final LocalProblemEvaluationDirectory evaluations;
    private final LocalProblemUseDirectory uses;
    private final ProblemSolutionMapper solutions;
    private final ObjectMapper json;
    private final Clock clock;
    private final ProblemEvaluationPlanWriter writer;

    public record Request(String id,String fingerprint) { }

    public Request request(Long problemId,String kind,String requestId,Object content) {
        String id=requestId==null ? UUID.randomUUID().toString() : requestId;
        if (!id.matches(com.example.pojo.dto.ProblemUseCommand.OPERATION_ID_PATTERN)) throw new BusinessException(400,"INVALID_OPERATION_ID");
        var user=com.example.common.web.auth.AuthContext.current();
        String fingerprint=cn.hutool.crypto.digest.DigestUtil.sha256Hex(json.writeValueAsBytes(
                List.of(problemId,kind,user==null ? 0L : user.userId(),content)));
        return new Request(id,fingerprint);
    }

    public ProblemEvaluationChangeVO replayOperation(Long problemId,Request request) {
        var row = changes.identity(request.id());
        if (row == null) return null;
        if (row.problemId() != problemId || !request.fingerprint().equals(row.fingerprint())) {
            throw new BusinessException(409,"EVALUATION_REQUEST_CONFLICT");
        }
        return get(problemId,request.id());
    }

    public <T extends com.example.pojo.vo.EvaluationChangeResult> T replay(Long problemId,Request request,Class<T> type) {
        var operation=replayOperation(problemId,request);
        if (operation==null) return null;
        String reply = changes.reply(request.id());
        if (reply==null) throw new BusinessException(503,"EVALUATION_REPLY_UNAVAILABLE");
        T result=json.readValue(reply,type);
        result.setOperation(operation);
        return result;
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public <T extends com.example.pojo.vo.EvaluationChangeResult> T remember(Request request,T result) {
        if (changes.remember(request.id(), request.fingerprint(), json.writeValueAsString(result)) != 1)
            throw new BusinessException(409, "EVALUATION_REQUEST_CONFLICT");
        return result;
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public ProblemEvaluationChangeVO stageCases(ProblemEntity problem,String kind,List<TestCaseEntity> cases,Request request) {
        var active=solutions.selectList(Wrappers.<ProblemSolutionEntity>lambdaQuery().eq(ProblemSolutionEntity::getProblemId,problem.getId())
                .eq(ProblemSolutionEntity::getActive,true).orderByAsc(ProblemSolutionEntity::getLanguage,ProblemSolutionEntity::getVersion));
        return stagePlan(problem,kind,new EvaluationChangePlan(cases,active.stream().map(ProblemSolutionEntity::getId).toList(),List.of()),request);
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public ProblemEvaluationChangeVO stagePlan(ProblemEntity problem,String kind,EvaluationChangePlan plan,Request request) {
        com.example.common.judge.CaseFiles.checkTotal(plan.cases());
        String id=request.id();
        if (Boolean.TRUE.equals(problem.getArchived())) throw new BusinessException(409,"Archived problems are read-only");
        uses.requireEvaluationWritable(problem.getId());
        if (changes.inProgress(problem.getId())) throw new BusinessException(409, "EVALUATION_CHANGE_IN_PROGRESS");
        var active=plan.activeSolutions().isEmpty() ? List.<ProblemSolutionEntity>of() : solutions.selectList(
                Wrappers.<ProblemSolutionEntity>lambdaQuery().eq(ProblemSolutionEntity::getProblemId,problem.getId())
                        .in(ProblemSolutionEntity::getId,plan.activeSolutions()).orderByAsc(ProblemSolutionEntity::getLanguage,ProblemSolutionEntity::getVersion));
        if (active.size()!=plan.activeSolutions().size()) throw new BusinessException(409,"EVALUATION_CHANGE_CONFLICT");
        var base=evaluations.capture(problem.getProblemKey());
        var target=evaluations.storeSnapshot(problem,active.stream().map(row ->
                new ProblemEvaluationDataVO.ReferenceVersion(row.getId(),row.getLanguage(),row.getVersion())).toList(),
                plan.cases().stream().map(row -> new ProblemEvaluationDataVO.Case(row.getCaseIndex(),row.getInputData(),
                        row.getExpectedOutput(),Boolean.TRUE.equals(row.getSample()))).toList());
        LocalDateTime now=LocalDateTime.now(clock);
        try {
            changes.insertChange(id, problem.getId(), kind, request.fingerprint(), base.evaluationVersion(),
                    target.evaluationVersion(), json.writeValueAsString(plan), now);
        } catch (DuplicateKeyException conflict) {
            throw new BusinessException(409,"EVALUATION_REQUEST_CONFLICT");
        }
        var affected = changes.affectedContests(problem.getId(), now);
        // The parent lock also serializes use prepare/commit. Freeze scope before releasing it;
        // a contest ending during a dependency outage must not disappear from this operation.
        for (Long contestId : affected) changes.addScope(id, contestId);
        if (affected.isEmpty()) {
            long sequence = changes.sequence(id);
            writer.apply(problem.getId(),sequence,base.evaluationVersion(),target.evaluationVersion(),plan);
            changes.applyImmediately(id, now);
            writer.invalidateAfterCommit();
        }
        return get(problem.getId(),id);
    }

    public ProblemEvaluationChangeVO get(Long problemId,String operationId) {
        var row = changes.summary(problemId, operationId);
        if (row == null) throw new BusinessException(404, "EVALUATION_CHANGE_NOT_FOUND");
        var progress = changes.progress(operationId);
        boolean effective = row.effectiveAt() != null;
        boolean available = effective && "APPLIED".equals(row.state()) && row.error() == null;
        return new ProblemEvaluationChangeVO(row.id(), row.sequence(), row.kind(), row.state(),
                effective, available && progress.pending() == 0, available, progress.total(), progress.completed(),
                progress.superseded(), progress.pending(), row.error(), row.createdAt(), row.updatedAt());
    }

    public ProblemEvaluationChangeVO latest(Long problemId) {
        String id = changes.latest(problemId);
        return id == null ? null : get(problemId, id);
    }
}
