package com.example.problem.domain;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.ProblemEvaluationEntity;
import com.example.pojo.entity.ProblemSolutionEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.enums.Language;
import com.example.pojo.vo.ExecutionLimits;
import com.example.pojo.vo.ProblemEvaluationDataVO;
import com.example.pojo.vo.ProblemEvaluationVO;
import com.example.pojo.vo.ProblemFactsVO;
import com.example.problem.mapper.ProblemEvaluationMapper;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.ProblemSolutionMapper;
import com.example.problem.mapper.TestCaseMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/** Reads only problem-owned tables, without calling a public problem or submission service. */
@Service
@RequiredArgsConstructor
public class LocalProblemEvaluationDirectory implements ProblemEvaluationDirectory {
    private final ProblemMapper problems;
    private final ProblemSolutionMapper solutions;
    private final TestCaseMapper cases;
    private final ProblemEvaluationMapper evaluations;
    private final ObjectMapper mapper;

    @Override
    public ProblemFactsVO getFacts(String problemKey) {
        ProblemEntity problem = problems.selectOne(Wrappers.<ProblemEntity>lambdaQuery()
                .eq(ProblemEntity::getProblemKey, problemKey));
        if (problem == null) throw new BusinessException(404, "PROBLEM_NOT_FOUND");
        boolean ready = solutions.selectCount(Wrappers.<ProblemSolutionEntity>lambdaQuery()
                .eq(ProblemSolutionEntity::getProblemId, problem.getId())
                .eq(ProblemSolutionEntity::getActive, true)) > 0;
        return facts(problem, ready);
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ProblemEvaluationVO capture(String problemKey) {
        // All test/solution/limit writers use this same parent lock. Take it before any read
        // so a snapshot cannot combine limits from one change with cases from another.
        ProblemEntity problem = problems.selectOne(Wrappers.<ProblemEntity>lambdaQuery()
                .eq(ProblemEntity::getProblemKey, problemKey).last("FOR UPDATE"));
        if (problem == null) throw new BusinessException(404, "PROBLEM_NOT_FOUND");
        if (problem.getTimeLimitMs() == null || problem.getTimeLimitMs() <= 0
                || problem.getMemoryLimitMb() == null || problem.getMemoryLimitMb() <= 0) {
            throw new BusinessException(503, "EVALUATION_DATA_UNAVAILABLE");
        }
        List<ProblemEvaluationDataVO.ReferenceVersion> references = solutions.selectList(
                        Wrappers.<ProblemSolutionEntity>lambdaQuery()
                                .eq(ProblemSolutionEntity::getProblemId, problem.getId())
                                .eq(ProblemSolutionEntity::getActive, true)
                                .orderByAsc(ProblemSolutionEntity::getLanguage, ProblemSolutionEntity::getVersion).last("FOR UPDATE"))
                .stream().map(item -> new ProblemEvaluationDataVO.ReferenceVersion(
                        item.getId(), item.getLanguage(), item.getVersion())).toList();
        List<ProblemEvaluationDataVO.Case> testSet = cases.selectList(Wrappers.<TestCaseEntity>lambdaQuery()
                        .eq(TestCaseEntity::getProblemId, problem.getId()).orderByAsc(TestCaseEntity::getCaseIndex).last("FOR UPDATE"))
                .stream().map(item -> new ProblemEvaluationDataVO.Case(item.getCaseIndex(), item.getInputData(),
                        item.getExpectedOutput(), Boolean.TRUE.equals(item.getSample()))).toList();
        return storeSnapshot(problem,references,testSet);
    }

    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public ProblemEvaluationVO storeSnapshot(ProblemEntity problem,List<ProblemEvaluationDataVO.ReferenceVersion> references,
                                              List<ProblemEvaluationDataVO.Case> testSet) {
        var facts = facts(problem, !references.isEmpty());
        var base = new ExecutionLimits(problem.getTimeLimitMs(), problem.getMemoryLimitMb());
        var languages = EnumSet.of(Language.CPP17); // Generated input validators use C++.
        languages.addAll(facts.supportedLanguages());
        for (var reference : references) languages.add(Language.valueOf(reference.language()));
        var effective = ExecutionLimits.forLanguages(languages, base.timeLimitMs(), base.memoryLimitMb());
        boolean sharedLimits = effective.values().stream().allMatch(base::equals);
        boolean external = testSet.stream().anyMatch(row -> !row.sample() &&
                (com.example.common.judge.CaseFiles.referenced(row.inputData())
                        || com.example.common.judge.CaseFiles.referenced(row.expectedOutput())));
        var data = new ProblemEvaluationDataVO(external ? 3 : sharedLimits ? 1 : 2, facts, base.timeLimitMs(),
                base.memoryLimitMb(), ProblemEvaluationDataVO.COMPARISON_POLICY, references, testSet,
                sharedLimits && !external ? null : effective);
        String payload = mapper.writeValueAsString(data);
        String version = version(payload);
        ProblemEvaluationEntity existing = evaluations.selectById(version);
        if (existing != null) {
            if (!payload.equals(existing.getDataJson()) || !Objects.equals(problem.getId(), existing.getProblemId())) {
                throw new BusinessException(503, "EVALUATION_DATA_UNAVAILABLE");
            }
            return new ProblemEvaluationVO(version, existing.getCreatedAt(), data,
                    problem.getEvaluationChangeSequence()==null ? 0 : problem.getEvaluationChangeSequence());
        }
        ProblemEvaluationEntity row = new ProblemEvaluationEntity();
        row.setEvaluationVersion(version);
        row.setProblemId(problem.getId());
        row.setDataJson(payload);
        row.setCreatedAt(LocalDateTime.now().withNano(0));
        evaluations.insert(row);
        return new ProblemEvaluationVO(version, row.getCreatedAt(), data,
                problem.getEvaluationChangeSequence()==null ? 0 : problem.getEvaluationChangeSequence());
    }

    @Override
    public ProblemFactsVO getFactsById(Long problemId) {
        ProblemEntity problem=problems.selectById(problemId);
        if (problem==null) throw new BusinessException(404,"PROBLEM_NOT_FOUND");
        boolean ready=solutions.selectCount(Wrappers.<ProblemSolutionEntity>lambdaQuery()
                .eq(ProblemSolutionEntity::getProblemId,problemId).eq(ProblemSolutionEntity::getActive,true))>0;
        return facts(problem,ready);
    }

    public com.example.pojo.vo.ProblemReadinessVO readiness(String problemKey) {
        return readiness(getFacts(problemKey));
    }

    public com.example.pojo.vo.ProblemReadinessVO readinessById(Long problemId) {
        return readiness(getFactsById(problemId));
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public com.example.pojo.vo.ProblemReadinessVO checkForPublication(Long problemId) {
        // Contest reads may already have established a repeatable-read snapshot. Locking the
        // parent and then using plain reads would still see stale metadata/reference/case flags.
        ProblemEntity problem = problems.selectOne(Wrappers.<ProblemEntity>lambdaQuery()
                .eq(ProblemEntity::getId, problemId).last("FOR UPDATE"));
        if (problem == null) throw new BusinessException(404, "PROBLEM_NOT_FOUND");
        boolean referenceReady = !solutions.selectList(Wrappers.<ProblemSolutionEntity>lambdaQuery()
                .select(ProblemSolutionEntity::getId).eq(ProblemSolutionEntity::getProblemId, problemId)
                .eq(ProblemSolutionEntity::getActive, true).last("LIMIT 1 FOR UPDATE")).isEmpty();
        boolean hiddenReady = !cases.selectList(Wrappers.<TestCaseEntity>lambdaQuery()
                .select(TestCaseEntity::getId).eq(TestCaseEntity::getProblemId, problemId)
                .eq(TestCaseEntity::getSample, false).last("LIMIT 1 FOR UPDATE")).isEmpty();
        return new com.example.pojo.vo.ProblemReadinessVO(facts(problem, referenceReady), hiddenReady);
    }

    private com.example.pojo.vo.ProblemReadinessVO readiness(ProblemFactsVO facts) {
        boolean hiddenCasesReady = cases.selectCount(Wrappers.<TestCaseEntity>lambdaQuery()
                .eq(TestCaseEntity::getProblemId, facts.problemId())
                .eq(TestCaseEntity::getSample, false)) > 0;
        return new com.example.pojo.vo.ProblemReadinessVO(facts, hiddenCasesReady);
    }

    @Override
    public ProblemEvaluationVO getEvaluation(String evaluationVersion) {
        ProblemEvaluationEntity row = evaluations.selectById(evaluationVersion);
        if (row == null) throw new BusinessException(404, "EVALUATION_NOT_FOUND");
        if (!evaluationVersion.equals(version(row.getDataJson()))) {
            throw new BusinessException(503, "EVALUATION_DATA_UNAVAILABLE");
        }
        try {
            ProblemEvaluationDataVO data = mapper.readValue(row.getDataJson(), ProblemEvaluationDataVO.class);
            if (!data.supportsLimitPolicy() || data.problem() == null
                    || !Objects.equals(data.problem().problemId(), row.getProblemId())
                    || !ProblemEvaluationDataVO.COMPARISON_POLICY.equals(data.comparisonPolicy())
                    || data.timeLimitMs() <= 0 || data.memoryLimitMb() <= 0) {
                throw new BusinessException(503, "EVALUATION_DATA_UNAVAILABLE");
            }
            return new ProblemEvaluationVO(evaluationVersion, row.getCreatedAt(), data);
        } catch (JacksonException ex) {
            throw new BusinessException(503, "EVALUATION_DATA_UNAVAILABLE");
        }
    }

    private String version(String payload) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    private ProblemFactsVO facts(ProblemEntity problem, boolean ready) {
        List<Language> languages;
        try {
            languages = Arrays.stream(StringUtils.commaDelimitedListToStringArray(problem.getSupportedLanguages()))
                    .map(String::trim).map(Language::valueOf).distinct().toList();
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(503, "PROBLEM_FACTS_UNAVAILABLE");
        }
        String publication = "PUBLISHED".equals(problem.getPublicationStatus()) ? "PUBLISHED" : "DRAFT";
        return new ProblemFactsVO(problem.getId(), problem.getProblemKey(),
                Boolean.TRUE.equals(problem.getArchived()), publication, languages, ready);
    }
}
