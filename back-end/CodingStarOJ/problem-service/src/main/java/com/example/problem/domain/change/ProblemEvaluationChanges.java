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
import org.springframework.jdbc.core.JdbcTemplate;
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
    private final JdbcTemplate db;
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
        var rows=db.queryForList("SELECT problem_id,request_fingerprint FROM oj_problem_evaluation_change WHERE id=?",request.id());
        if (rows.isEmpty()) return null;
        var row=rows.getFirst();
        if (((Number)row.get("problem_id")).longValue()!=problemId || !request.fingerprint().equals(row.get("request_fingerprint"))) {
            throw new BusinessException(409,"EVALUATION_REQUEST_CONFLICT");
        }
        return get(problemId,request.id());
    }

    public <T extends com.example.pojo.vo.EvaluationChangeResult> T replay(Long problemId,Request request,Class<T> type) {
        var operation=replayOperation(problemId,request);
        if (operation==null) return null;
        String reply=db.queryForObject("SELECT reply_json FROM oj_problem_evaluation_change WHERE id=?",String.class,request.id());
        if (reply==null) throw new BusinessException(503,"EVALUATION_REPLY_UNAVAILABLE");
        T result=json.readValue(reply,type);
        result.setOperation(operation);
        return result;
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public <T extends com.example.pojo.vo.EvaluationChangeResult> T remember(Request request,T result) {
        if (db.update("UPDATE oj_problem_evaluation_change SET reply_json=? WHERE id=? AND request_fingerprint=?",
                json.writeValueAsString(result),request.id(),request.fingerprint())!=1) throw new BusinessException(409,"EVALUATION_REQUEST_CONFLICT");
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
        if (!db.queryForList("SELECT id FROM oj_problem_evaluation_change WHERE problem_id=? AND state NOT IN ('APPLIED','FAILED')",
                String.class,problem.getId()).isEmpty()) throw new BusinessException(409,"EVALUATION_CHANGE_IN_PROGRESS");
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
            db.update("""
                INSERT INTO oj_problem_evaluation_change
                (id,problem_id,kind,request_fingerprint,base_version,target_version,plan_json,state,next_attempt_at,created_at,updated_at)
                VALUES (?,?,?,?,?,?,?,'SCOPING',?,?,?)
                """,id,problem.getId(),kind,request.fingerprint(),base.evaluationVersion(),target.evaluationVersion(),json.writeValueAsString(plan),now,now,now);
        } catch (DuplicateKeyException conflict) {
            throw new BusinessException(409,"EVALUATION_REQUEST_CONFLICT");
        }
        var affected=db.queryForList("""
                SELECT contest_id FROM oj_problem_contest_use WHERE problem_id=? AND state='ACTIVE'
                AND (contest_status='DRAFT' OR (contest_status='PUBLISHED' AND end_at>?))
                ORDER BY contest_id
                """,Long.class,problem.getId(),now);
        // The parent lock also serializes use prepare/commit. Freeze scope before releasing it;
        // a contest ending during a dependency outage must not disappear from this operation.
        for (Long contestId:affected) db.update(
                "INSERT INTO oj_problem_evaluation_scope(operation_id,contest_id,command_json) VALUES(?,?,'{}')",id,contestId);
        if (affected.isEmpty()) {
            long sequence=db.queryForObject("SELECT sequence_id FROM oj_problem_evaluation_change WHERE id=?",Long.class,id);
            writer.apply(problem.getId(),sequence,base.evaluationVersion(),target.evaluationVersion(),plan);
            db.update("UPDATE oj_problem_evaluation_change SET state='APPLIED',effective_at=? WHERE id=?",now,id);
            writer.invalidateAfterCommit();
        }
        return get(problem.getId(),id);
    }

    public ProblemEvaluationChangeVO get(Long problemId,String operationId) {
        var rows=db.query("SELECT * FROM oj_problem_evaluation_change WHERE problem_id=? AND id=?",(row,index) -> {
            var progress=db.queryForMap("SELECT COALESCE(SUM(total),0) total,COALESCE(SUM(completed),0) completed,COALESCE(SUM(superseded),0) superseded,COALESCE(SUM(pending),0) pending FROM oj_problem_evaluation_scope WHERE operation_id=?",operationId);
            long total=((Number)progress.get("total")).longValue(), completed=((Number)progress.get("completed")).longValue();
            long superseded=((Number)progress.get("superseded")).longValue(), pending=((Number)progress.get("pending")).longValue();
            boolean effective=row.getTimestamp("effective_at")!=null;
            boolean available=effective && row.getString("state").equals("APPLIED") && row.getString("last_error")==null;
            return new ProblemEvaluationChangeVO(row.getString("id"),row.getLong("sequence_id"),row.getString("kind"),row.getString("state"),
                    effective,available && row.getString("state").equals("APPLIED") && pending==0,available,total,completed,superseded,pending,row.getString("last_error"),
                    row.getTimestamp("created_at").toLocalDateTime(),row.getTimestamp("updated_at").toLocalDateTime());
        },problemId,operationId);
        if (rows.isEmpty()) throw new BusinessException(404,"EVALUATION_CHANGE_NOT_FOUND");
        return rows.getFirst();
    }

    public ProblemEvaluationChangeVO latest(Long problemId) {
        var ids=db.queryForList("SELECT id FROM oj_problem_evaluation_change WHERE problem_id=? ORDER BY sequence_id DESC LIMIT 1",String.class,problemId);
        return ids.isEmpty() ? null : get(problemId,ids.getFirst());
    }
}
