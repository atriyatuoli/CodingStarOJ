package com.example.problem.service.impl;

import com.example.common.judge.CaseFiles;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.common.judge.TestCaseInputNormalizer;
import com.example.pojo.dto.SaveProblemDTO;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.entity.ProblemSolutionEntity;
import com.example.pojo.entity.TestCaseEntity;
import com.example.pojo.enums.Language;
import com.example.pojo.enums.ProblemDifficulty;
import com.example.pojo.enums.ProblemStatementFormat;
import com.example.pojo.enums.ProblemPublicationStatus;
import com.example.pojo.vo.ExecutionLimits;
import com.example.pojo.vo.ProblemAdminSummaryVO;
import com.example.pojo.vo.ProblemAdminVO;
import com.example.pojo.vo.ProblemDetailVO;
import com.example.pojo.vo.ProblemSummaryVO;
import com.example.pojo.vo.ProblemSampleVO;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.mapper.ProblemSolutionMapper;
import com.example.problem.mapper.TestCaseMapper;
import com.example.problem.service.ContestVisibilityService;
import com.example.problem.service.ProblemService;
import com.example.problem.service.TestCaseIndexAllocator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.Locale;
import java.util.UUID;

/**
 * 题目服务实现类
 * 符合阿里巴巴开发手册规范：
 * 1. 使用 Slf4j 日志记录关键操作
 * 2. 使用 Redis 缓存提高查询性能
 * 3. 事务边界清晰，只在需要时使用 @Transactional
 * 4. 参数校验严格，异常信息明确
 *
 * @author CodingStarOJ
 */
@Slf4j
@Service
public class ProblemServiceImpl implements ProblemService {
    private static final int MAX_TITLE_LENGTH = 255;
    private static final int MAX_TEXT_LENGTH = 100_000;
    private static final int MAX_STATEMENT_BYTES = 300_000;
    private static final long MIN_TIME_LIMIT_MS = 100;
    private static final long MAX_TIME_LIMIT_MS = 60_000;
    private static final long MIN_MEMORY_LIMIT_MB = 16;
    private static final long MAX_MEMORY_LIMIT_MB = 2_048;

    private final ProblemMapper problemMapper;
    private final TestCaseMapper testCaseMapper;
    private final TestCaseIndexAllocator testCaseIndexAllocator;
    private final ProblemSolutionMapper solutionMapper;
    private final ContestVisibilityService contestVisibilityService;

    public ProblemServiceImpl(
            ProblemMapper problemMapper,
            TestCaseMapper testCaseMapper,
            TestCaseIndexAllocator testCaseIndexAllocator,
            ProblemSolutionMapper solutionMapper,
            ContestVisibilityService contestVisibilityService
    ) {
        this.problemMapper = problemMapper;
        this.testCaseMapper = testCaseMapper;
        this.testCaseIndexAllocator = testCaseIndexAllocator;
        this.solutionMapper = solutionMapper;
        this.contestVisibilityService = contestVisibilityService;
    }

    @Override
    public List<ProblemSummaryVO> listProblems() {
        return listProblems(null, null);
    }

    @Override
    public List<ProblemSummaryVO> listProblems(String keyword, ProblemDifficulty difficulty) {
        return toPublicSummaries(problemMapper.selectPublished(
                trimToNull(keyword), difficulty == null ? null : difficulty.name()));
    }

    private List<ProblemSummaryVO> toPublicSummaries(List<ProblemEntity> problems) {
        Set<Long> readyProblemIds = activeReferenceProblemIds();
        List<ProblemEntity> published = problems.stream()
                .filter(problem -> !Boolean.TRUE.equals(problem.getArchived()))
                .filter(this::isPublished)
                .filter(problem -> readyProblemIds.contains(problem.getId()))
                .toList();
        // A problem owned by a running contest disappears from the public library.
        // The contest link, not a copied flag on the problem, is the source of truth.
        Set<Long> hidden = contestVisibilityService.hiddenProblemIds(
                published.stream().map(ProblemEntity::getId).toList());
        return published.stream()
                .filter(problem -> !hidden.contains(problem.getId()))
                .map(problem -> toSummary(problem, true))
                .toList();
    }
    /**
     * 获取题目详情
     * 使用 Redis 缓存，cacheName = "problemDetail"
     * 缓存 1 小时后过期
     *
     * @param problemKey 题目标识
     * @return 题目详情 VO
     */
    @Override
    @Cacheable(value = "problemDetail", key = "'numbered:' + #problemKey", unless = "#result == null")
    public ProblemDetailVO getProblemDetail(String problemKey) {
        log.debug("查询题目详情, problemKey={}", problemKey);
        return toDetail(getProblemEntityIncludingArchived(problemKey));
    }

    /**
     * 获取管理用题目列表
     * 使用 Redis 缓存，cacheName = "problemList"
     *
     * @return 题目管理摘要列表
     */
    @Override
    @Cacheable(value = "problemList", key = "'admin-summary-v4'", unless = "#result == null || #result.isEmpty()")
    public List<ProblemAdminSummaryVO> listProblemsForManagement() {
        log.debug("查询管理用题目列表");
        Set<Long> readyProblemIds = activeReferenceProblemIds();
        return problemMapper.selectList(Wrappers.<ProblemEntity>lambdaQuery()
                        .select(ProblemEntity::getId, ProblemEntity::getProblemKey, ProblemEntity::getTitle,
                                ProblemEntity::getTimeLimitMs, ProblemEntity::getMemoryLimitMb, ProblemEntity::getSupportedLanguages,
                                ProblemEntity::getPublicationStatus, ProblemEntity::getArchived, ProblemEntity::getCreatedAt,
                                ProblemEntity::getUpdatedAt)
                        .orderByAsc(ProblemEntity::getArchived)
                        .orderByAsc(ProblemEntity::getId))
                .stream()
                .map(problem -> toAdminSummary(problem, readyProblemIds.contains(problem.getId())))
                .toList();
    }

    /**
     * 获取管理用题目详情
     * 使用 Redis 缓存，key = "problem:admin:" + problemKey
     *
     * @param problemKey 题目标识
     * @return 题目管理 VO
     */
    @Override
    @Cacheable(value = "problemAdmin", key = "'numbered:' + #problemKey", unless = "#result == null")
    public ProblemAdminVO getProblemForManagement(String problemKey) {
        log.debug("查询管理用题目详情, problemKey={}", problemKey);
        return toAdmin(getProblemEntityIncludingArchived(problemKey));
    }

    /**
     * 创建题目
     * 创建成功后清除题目列表缓存
     *
     * @param request 题目保存 DTO
     * @return 题目管理 VO
     */
    @Transactional(rollbackFor = Exception.class)
    @CacheEvict(value = "problemList", allEntries = true)
    @Override
    public ProblemAdminVO createProblem(SaveProblemDTO request) {
        log.info("创建题目, problemKey={}", request.getProblemKey());
        return createProblem(request, ProblemPublicationStatus.PUBLISHED);
    }

    /**
     * 创建题目草稿
     * 创建成功后清除题目列表缓存
     *
     * @param request 题目保存 DTO
     * @return 题目管理 VO
     */
    @Transactional(rollbackFor = Exception.class)
    @CacheEvict(value = "problemList", allEntries = true)
    @Override
    public ProblemAdminVO createProblemDraft(SaveProblemDTO request) {
        log.info("创建题目草稿, problemKey={}", request.getProblemKey());
        return createProblem(request, ProblemPublicationStatus.DRAFT);
    }

    private ProblemAdminVO createProblem(SaveProblemDTO request, ProblemPublicationStatus publicationStatus) {
        ValidatedProblem values = validate(request, null, null);
        LocalDateTime now = LocalDateTime.now();
        ProblemEntity problem = new ProblemEntity();
        apply(problem, values);
        problem.setArchived(false);
        problem.setPublicationStatus(publicationStatus.name());
        problem.setNextCaseIndex(2);
        problem.setCreatedAt(now);
        problem.setUpdatedAt(now);
        // The temporary value is only visible within this creation transaction.
        problem.setProblemKey(UUID.randomUUID().toString());
        problemMapper.insert(problem);
        long number = problem.getId();
        if (number > 99999) throw new BusinessException(409, "题目编号已用尽");
        problem.setProblemKey(String.format(Locale.ROOT, "P%05d", number));
        problemMapper.updateById(problem);
        insertSampleCase(problem, 1, now);
        return toAdmin(problem);
    }

    /**
     * 发布题目
     * 发布成功后清除相关缓存
     *
     * @param problemKey 题目标识
     * @return 是否成功
     */
    @Transactional(rollbackFor = Exception.class)
    @CacheEvict(value = {"problemDetail", "problemList"}, allEntries = true)
    @Override
    public boolean publishProblem(String problemKey) {
        log.info("发布题目, problemKey={}", problemKey);
        ProblemEntity problem = getProblemEntityIncludingArchived(problemKey);
        if (Boolean.TRUE.equals(problem.getArchived())) {
            throw new BusinessException(409, "Archived problems cannot be published");
        }
        if (isPublished(problem)) return true;
        if (problemMapper.lockById(problem.getId()) == null) {
            throw new BusinessException(404, "Problem not found: " + problemKey);
        }
        ProblemEntity current = getProblemEntityIncludingArchived(problemKey);
        if (Boolean.TRUE.equals(current.getArchived())) {
            throw new BusinessException(409, "Archived problems cannot be published");
        }
        if (isPublished(current)) return true;
        if (!ProblemPublicationStatus.DRAFT.name().equals(current.getPublicationStatus())) {
            throw new BusinessException(409, "Problem is not ready for publication");
        }
        int updated = problemMapper.update(null, Wrappers.<ProblemEntity>lambdaUpdate()
                .eq(ProblemEntity::getId, current.getId())
                .eq(ProblemEntity::getPublicationStatus, ProblemPublicationStatus.DRAFT.name())
                .set(ProblemEntity::getPublicationStatus, ProblemPublicationStatus.PUBLISHED.name())
                .set(ProblemEntity::getUpdatedAt, LocalDateTime.now()));
        if (updated != 1) throw new BusinessException(409, "Problem changed while publishing; retry");
        return true;
    }

    @Override
    public boolean isPublished(ProblemEntity problem) {
        return problem != null
                && !Boolean.TRUE.equals(problem.getArchived())
                && ProblemPublicationStatus.PUBLISHED.name().equals(problem.getPublicationStatus());
    }

    /**
     * 添加样例测试用例
     * 添加成功后清除相关缓存
     *
     * @param problemKey 题目标识
     * @param samples 样例列表
     */
    @Transactional(rollbackFor = Exception.class)
    @CacheEvict(value = {"problemDetail", "problemAdmin"}, key = "'numbered:' + #problemKey")
    @Override
    public void addSampleCases(String problemKey, List<ProblemSampleVO> samples) {
        log.info("添加样例测试用例, problemKey={}, count={}", problemKey, samples != null ? samples.size() : 0);
        if (samples == null || samples.isEmpty() || samples.size() > 5) {
            throw new BusinessException(400, "samples must contain between 1 and 5 entries");
        }
        ProblemEntity problem = getProblemEntityIncludingArchived(problemKey);
        if (Boolean.TRUE.equals(problem.getArchived())) {
            throw new BusinessException(409, "Archived problems are read-only");
        }
        List<ProblemSampleVO> normalized = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < samples.size(); i++) {
            ProblemSampleVO sample = samples.get(i);
            if (sample == null || sample.getInputData() == null || sample.getOutputData() == null
                    || sample.getOutputData().isBlank()) {
                throw new BusinessException(400, "sample input/output is required");
            }
            String input = TestCaseInputNormalizer.normalizeLineEndings(sample.getInputData());
            String output = TestCaseInputNormalizer.normalizeLineEndings(sample.getOutputData());
            if (TestCaseInputNormalizer.utf8Length(input) > CaseFiles.SAMPLE
                    || TestCaseInputNormalizer.utf8Length(output) > CaseFiles.SAMPLE) {
                throw new BusinessException(400, "sample input/output is too long");
            }
            if (!seen.add(TestCaseInputNormalizer.canonicalizeForDuplicateCheck(input))) {
                throw new BusinessException(409, "sample inputs must be unique");
            }
            ProblemSampleVO value = new ProblemSampleVO();
            value.setIndex(i + 1);
            value.setInputData(input);
            value.setOutputData(output);
            normalized.add(value);
        }
        problem = lockCurrentProblem(problemKey);
        contestVisibilityService.requireProblemMetadataWritable(problem.getId());
        if (Boolean.TRUE.equals(problem.getArchived())) {
            throw new BusinessException(409, "Archived problems are read-only");
        }
        List<TestCaseEntity> existing = listTestCases(problem.getId());
        Set<String> hiddenInputs = existing.stream()
                .filter(item -> !Boolean.TRUE.equals(item.getSample()))
                .map(CaseFiles::input)
                .map(TestCaseInputNormalizer::canonicalizeForDuplicateCheck)
                .map(CaseFiles::hash)
                .collect(Collectors.toSet());
        if (normalized.stream().map(ProblemSampleVO::getInputData)
                .map(TestCaseInputNormalizer::canonicalizeForDuplicateCheck)
                .map(CaseFiles::hash)
                .anyMatch(hiddenInputs::contains)) {
            throw new BusinessException(409, "Sample input duplicates an existing judge case");
        }
        problem.setSampleInput(normalized.getFirst().getInputData());
        problem.setSampleOutput(normalized.getFirst().getOutputData());
        problem.setUpdatedAt(LocalDateTime.now());
        problemMapper.updateById(problem);
        List<TestCaseEntity> sampleRows = existing.stream().filter(item -> Boolean.TRUE.equals(item.getSample())).toList();
        boolean samplesChanged = sampleRows.size() != normalized.size();
        if (!samplesChanged) {
            for (int i = 0; i < normalized.size(); i++) {
                if (!normalized.get(i).getInputData().equals(sampleRows.get(i).getInputData())
                        || !normalized.get(i).getOutputData().equals(sampleRows.get(i).getExpectedOutput())) {
                    samplesChanged = true;
                    break;
                }
            }
        }
        for (int i = 0; i < normalized.size(); i++) {
            ProblemSampleVO sample = normalized.get(i);
            TestCaseEntity row;
            if (i < sampleRows.size()) {
                row = sampleRows.get(i);
            } else {
                int caseIndex = testCaseIndexAllocator.allocate(problem.getId(), 1).getFirst();
                row = new TestCaseEntity();
                row.setCaseIndex(caseIndex);
            }
            row.setProblemId(problem.getId());
            row.setInputData(sample.getInputData());
            row.setExpectedOutput(sample.getOutputData());
            row.setSample(true);
            if (row.getCreatedAt() == null) row.setCreatedAt(LocalDateTime.now());
            if (row.getId() == null) testCaseMapper.insert(row); else testCaseMapper.updateById(row);
        }
        for (int i = normalized.size(); i < sampleRows.size(); i++) {
            testCaseMapper.deleteById(sampleRows.get(i).getId());
        }
        if (samplesChanged) {
            // Changing a sample changes the executable contract.  Existing
            // reference solutions must be checked again before the problem can
            // become visible to students.
            solutionMapper.update(null, Wrappers.<ProblemSolutionEntity>lambdaUpdate()
                    .eq(ProblemSolutionEntity::getProblemId, problem.getId())
                    .eq(ProblemSolutionEntity::getActive, true)
                    .set(ProblemSolutionEntity::getActive, false)
                    .set(ProblemSolutionEntity::getUpdatedAt, LocalDateTime.now()));
        }
        // Protected sample changes only reach this point when no unfinished use exists.
    }
    @Transactional
    @Override
    public ProblemAdminVO updateProblem(String problemKey, SaveProblemDTO request) {
        ProblemEntity problem = lockCurrentProblem(problemKey);
        if (Boolean.TRUE.equals(problem.getArchived())) throw new BusinessException(409,"Archived problems are read-only");
        // 判题契约快照：只有样例、时限、内存或支持语言变化时才需要作废 active 标程。
        String sampleInputBefore = problem.getSampleInput();
        String sampleOutputBefore = problem.getSampleOutput();
        Long timeLimitBefore = problem.getTimeLimitMs();
        Long memoryLimitBefore = problem.getMemoryLimitMb();
        String languagesBefore = problem.getSupportedLanguages();
        ValidatedProblem values = validate(request, problem.getProblemKey(), problem);
        apply(problem, values);
        boolean judgingContractChanged =
                !java.util.Objects.equals(sampleInputBefore, problem.getSampleInput())
                        || !java.util.Objects.equals(sampleOutputBefore, problem.getSampleOutput())
                        || !java.util.Objects.equals(timeLimitBefore, problem.getTimeLimitMs())
                        || !java.util.Objects.equals(memoryLimitBefore, problem.getMemoryLimitMb())
                        || !java.util.Objects.equals(languagesBefore, problem.getSupportedLanguages());
        if (judgingContractChanged) contestVisibilityService.requireProblemMetadataWritable(problem.getId());
        LocalDateTime now = LocalDateTime.now();
        problem.setUpdatedAt(now);
        problemMapper.updateById(problem);
        if (judgingContractChanged) {
            syncSampleCase(problem);
            // 样例同步本身不会停用标程，因此这里统一承担“契约变化即作废”的职责，
            // 且纯题面/难度/标签修改会跳过该 update，从而保留 referenceReady 状态。
            solutionMapper.update(null, Wrappers.<ProblemSolutionEntity>lambdaUpdate()
                    .eq(ProblemSolutionEntity::getProblemId, problem.getId())
                    .eq(ProblemSolutionEntity::getActive, true)
                    .set(ProblemSolutionEntity::getActive, false)
                    .set(ProblemSolutionEntity::getUpdatedAt, now));
        }
        // Contract changes are rejected while any unfinished contest depends on this problem.
        // There is no cross-owner rejudge or HTTP call under this problem transaction.
        return toAdmin(problem);
    }

    @Transactional
    @Override
    public void archiveProblem(String problemKey) {
        ProblemEntity problem = getProblemEntityIncludingArchived(problemKey);
        if (Boolean.TRUE.equals(problem.getArchived())) return;
        problem = lockCurrentProblem(problemKey);
        if (Boolean.TRUE.equals(problem.getArchived())) return;
        contestVisibilityService.requireProblemMetadataWritable(problem.getId());
        problemMapper.update(null, Wrappers.<ProblemEntity>lambdaUpdate()
                .eq(ProblemEntity::getId, problem.getId())
                .eq(ProblemEntity::getArchived, false)
                .set(ProblemEntity::getArchived, true)
                .set(ProblemEntity::getUpdatedAt, LocalDateTime.now()));
    }

    @Transactional
    @Override
    public ProblemAdminVO restoreProblem(String problemKey) {
        ProblemEntity problem = getProblemEntityIncludingArchived(problemKey);
        if (Boolean.TRUE.equals(problem.getArchived())) {
            problem = lockCurrentProblem(problemKey);
            contestVisibilityService.requireProblemMetadataWritable(problem.getId());
            problem.setArchived(false);
            problem.setUpdatedAt(LocalDateTime.now());
            problemMapper.updateById(problem);
        }
        return toAdmin(problem);
    }

    @Override
    public ProblemEntity getProblemEntity(String problemKey) {
        ProblemEntity problem = findByKey(problemKey, false);
        if (problem == null) {
            throw new BusinessException(404, "Problem not found: " + problemKey);
        }
        // This method is used by public/student flows. If a legacy migration was
        // skipped or a corrupted value was persisted, quarantine it in-memory as
        // DRAFT so callers that still perform their own role checks fail closed.
        normalizeUnknownPublicationStatus(problem);
        return problem;
    }

    @Override
    public ProblemEntity getProblemEntityIncludingArchived(String problemKey) {
        ProblemEntity problem = findByKey(problemKey, true);
        if (problem == null) {
            throw new BusinessException(404, "Problem not found: " + problemKey);
        }
        return problem;
    }

    @Transactional
    @Override
    public ProblemEntity lockProblemForUpdate(String problemKey) {
        ProblemEntity problem = lockCurrentProblem(problemKey);
        contestVisibilityService.requireEvaluationWritable(problem.getId());
        return problem;
    }

    @Override
    public ProblemEntity lockCurrentProblem(String problemKey) {
        var problem = problemMapper.selectOne(Wrappers.<ProblemEntity>lambdaQuery()
                .eq(ProblemEntity::getProblemKey, problemKey).last("FOR UPDATE"));
        if (problem == null) throw new BusinessException(404,"Problem not found: " + problemKey);
        return problem;
    }

    @Override
    public List<TestCaseEntity> listTestCases(Long problemId) {
        return testCaseMapper.selectList(Wrappers.<TestCaseEntity>lambdaQuery()
                .eq(TestCaseEntity::getProblemId, problemId)
                .orderByAsc(TestCaseEntity::getCaseIndex));
    }

    @Override
    public boolean supports(ProblemEntity problem, Language language) {
        return parseLanguages(problem.getSupportedLanguages()).contains(language);
    }

    @Override
    public boolean hasActiveReferenceSolution(Long problemId) {
        if (problemId == null) return false;
        return solutionMapper.selectCount(Wrappers.<ProblemSolutionEntity>lambdaQuery()
                .eq(ProblemSolutionEntity::getProblemId, problemId)
                .eq(ProblemSolutionEntity::getActive, true)) > 0;
    }

    @Override
    public void requireActiveReferenceSolution(ProblemEntity problem) {
        if (problem == null || !hasActiveReferenceSolution(problem.getId())) {
            throw new BusinessException(409, "Problem is still a draft; verify a reference solution first");
        }
    }

    private Set<Long> activeReferenceProblemIds() {
        return solutionMapper.selectObjs(Wrappers.<ProblemSolutionEntity>lambdaQuery()
                        .select(ProblemSolutionEntity::getProblemId)
                        .eq(ProblemSolutionEntity::getActive, true))
                .stream()
                .map(value -> ((Number) value).longValue())
                .collect(Collectors.toSet());
    }

    private ProblemEntity findByKey(String problemKey, boolean includeArchived) {
        String normalized = trimToNull(problemKey);
        if (normalized == null) return null;
        var query = Wrappers.<ProblemEntity>lambdaQuery()
                .eq(ProblemEntity::getProblemKey, normalized);
        if (!includeArchived) query.eq(ProblemEntity::getArchived, false);
        return problemMapper.selectOne(query);
    }

    private ValidatedProblem validate(SaveProblemDTO request, String existingKey, ProblemEntity existingProblem) {
        if (request == null) throw new BusinessException(400, "request body is required");
        String key = trimToNull(request.getProblemKey());
        if (key != null && !key.equals(existingKey)) {
            throw new BusinessException(400, "题目编号由系统分配，不能指定或修改");
        }
        key = existingKey;

        String title = requiredText(request.getTitle(), "title", MAX_TITLE_LENGTH);
        String description = requiredText(request.getDescription(), "description", MAX_TEXT_LENGTH);
        String inputDescription = requiredText(request.getInputDescription(), "inputDescription", MAX_TEXT_LENGTH);
        String outputDescription = requiredText(request.getOutputDescription(), "outputDescription", MAX_TEXT_LENGTH);
        String constraints = optionalText(request.getConstraints(), "constraints", MAX_TEXT_LENGTH);
        String sampleInput = sampleText(request.getSampleInput(), "sampleInput");
        String sampleOutput = sampleText(request.getSampleOutput(), "sampleOutput");
        if (sampleOutput.isBlank()) throw new BusinessException(400, "sampleOutput is required");

        ProblemStatementFormat statementFormat = request.getStatementFormat();
        if (statementFormat == null && existingProblem != null) {
            statementFormat = ProblemStatementFormat.from(existingProblem.getStatementFormat());
        }
        if (statementFormat == null) statementFormat = ProblemStatementFormat.PLAIN;
        String statementContent = request.getStatementContent();
        if (statementContent == null && existingProblem != null) statementContent = existingProblem.getStatementContent();
        statementContent = normalizeStatementContent(statementContent);

        long timeLimitMs = requireRange(request.getTimeLimitMs(), "timeLimitMs", MIN_TIME_LIMIT_MS, MAX_TIME_LIMIT_MS);
        long memoryLimitMb = requireRange(request.getMemoryLimitMb(), "memoryLimitMb", MIN_MEMORY_LIMIT_MB, MAX_MEMORY_LIMIT_MB);
        Set<Language> languages = new LinkedHashSet<>();
        if (request.getSupportedLanguages() != null) {
            request.getSupportedLanguages().stream().filter(java.util.Objects::nonNull).forEach(languages::add);
        }
        if (languages.isEmpty()) throw new BusinessException(400, "supportedLanguages is required");

        return new ValidatedProblem(
                key, statementFormat, statementContent, title, description, inputDescription, outputDescription,
                sampleInput, sampleOutput, constraints, timeLimitMs, memoryLimitMb, new ArrayList<>(languages)
        );
    }

    private void apply(ProblemEntity problem, ValidatedProblem values) {
        problem.setProblemKey(values.problemKey());
        problem.setStatementFormat(values.statementFormat().name());
        problem.setStatementContent(values.statementContent());
        problem.setTitle(values.title());
        problem.setDescription(values.description());
        problem.setInputDescription(values.inputDescription());
        problem.setOutputDescription(values.outputDescription());
        problem.setSampleInput(values.sampleInput());
        problem.setSampleOutput(values.sampleOutput());
        problem.setConstraintsText(values.constraints());
        problem.setTimeLimitMs(values.timeLimitMs());
        problem.setMemoryLimitMb(values.memoryLimitMb());
        problem.setSupportedLanguages(values.languages().stream().map(Enum::name).collect(java.util.stream.Collectors.joining(",")));
    }

    private void syncSampleCase(ProblemEntity problem) {
        List<TestCaseEntity> cases = listTestCases(problem.getId());
        String canonicalSampleInput = TestCaseInputNormalizer.canonicalizeForDuplicateCheck(problem.getSampleInput());
        boolean duplicatesHiddenCase = cases.stream()
                .filter(item -> !Boolean.TRUE.equals(item.getSample()))
                .map(CaseFiles::input)
                .map(TestCaseInputNormalizer::canonicalizeForDuplicateCheck)
                .anyMatch(canonicalSampleInput::equals);
        if (duplicatesHiddenCase) {
            throw new BusinessException(409, "Sample input duplicates an existing judge case");
        }

        TestCaseEntity sample = cases.stream().filter(item -> Boolean.TRUE.equals(item.getSample())).findFirst().orElse(null);
        if (sample == null) {
            int nextIndex = testCaseIndexAllocator.allocate(problem.getId(), 1).getFirst();
            insertSampleCase(problem, nextIndex, LocalDateTime.now());
            return;
        }
        sample.setInputData(problem.getSampleInput());
        sample.setExpectedOutput(problem.getSampleOutput());
        testCaseMapper.updateById(sample);
    }

    private void insertSampleCase(ProblemEntity problem, int caseIndex, LocalDateTime createdAt) {
        TestCaseEntity sample = new TestCaseEntity();
        sample.setProblemId(problem.getId());
        sample.setCaseIndex(caseIndex);
        sample.setInputData(problem.getSampleInput());
        sample.setExpectedOutput(problem.getSampleOutput());
        sample.setSample(true);
        sample.setCreatedAt(createdAt);
        testCaseMapper.insert(sample);
    }

    private String requiredText(String value, String field, int maxLength) {
        String normalized = trimToNull(value);
        if (normalized == null) throw new BusinessException(400, field + " is required");
        if (normalized.length() > maxLength) throw new BusinessException(400, field + " is too long");
        return normalized;
    }

    private String optionalText(String value, String field, int maxLength) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.length() > maxLength) throw new BusinessException(400, field + " is too long");
        return normalized;
    }

    private String sampleText(String value, String field) {
        String normalized = value == null ? "" : value.replace("\r\n", "\n").replace('\r', '\n');
        if (TestCaseInputNormalizer.utf8Length(normalized) > CaseFiles.SAMPLE) throw new BusinessException(400, field + " is too long");
        return normalized;
    }

    private String normalizeStatementContent(String value) {
        String normalized = value == null ? "" : value.replace("\r\n", "\n").replace('\r', '\n');
        if (normalized.getBytes(StandardCharsets.UTF_8).length > MAX_STATEMENT_BYTES) {
            throw new BusinessException(400, "statementContent is too long");
        }
        return normalized;
    }

    private long requireRange(Long value, String field, long minimum, long maximum) {
        if (value == null || value < minimum || value > maximum) {
            throw new BusinessException(400, field + " must be between " + minimum + " and " + maximum);
        }
        return value;
    }

    private String safePublicationStatusForView(ProblemEntity problem) {
        return ProblemPublicationStatus.PUBLISHED.name().equals(problem.getPublicationStatus())
                ? ProblemPublicationStatus.PUBLISHED.name()
                : ProblemPublicationStatus.DRAFT.name();
    }

    private void normalizeUnknownPublicationStatus(ProblemEntity problem) {
        String status = problem.getPublicationStatus();
        if (!ProblemPublicationStatus.PUBLISHED.name().equals(status)
                && !ProblemPublicationStatus.DRAFT.name().equals(status)) {
            problem.setPublicationStatus(ProblemPublicationStatus.DRAFT.name());
        }
    }

    private String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private ProblemSummaryVO toSummary(ProblemEntity problem, boolean referenceReady) {
        ProblemSummaryVO vo = new ProblemSummaryVO();
        copySummary(problem, vo, referenceReady);
        return vo;
    }

    private ProblemAdminSummaryVO toAdminSummary(ProblemEntity problem, boolean referenceReady) {
        ProblemAdminSummaryVO vo = new ProblemAdminSummaryVO();
        vo.setDomainId(problem.getId());
        copySummary(problem, vo, referenceReady);
        vo.setArchived(Boolean.TRUE.equals(problem.getArchived()));
        vo.setCreatedAt(problem.getCreatedAt());
        vo.setUpdatedAt(problem.getUpdatedAt());
        return vo;
    }

    private ProblemDetailVO toDetail(ProblemEntity problem) {
        ProblemDetailVO vo = new ProblemDetailVO();
        copyDetail(problem, vo, hasActiveReferenceSolution(problem.getId()));
        return vo;
    }

    private ProblemAdminVO toAdmin(ProblemEntity problem) {
        ProblemAdminVO vo = new ProblemAdminVO();
        copyDetail(problem, vo, hasActiveReferenceSolution(problem.getId()));
        vo.setArchived(Boolean.TRUE.equals(problem.getArchived()));
        vo.setCreatedAt(problem.getCreatedAt());
        vo.setUpdatedAt(problem.getUpdatedAt());
        return vo;
    }

    private void copySummary(ProblemEntity problem, ProblemSummaryVO vo, boolean referenceReady) {
        vo.setId(problem.getProblemKey());
        vo.setTitle(problem.getTitle());
        vo.setTimeLimitMs(problem.getTimeLimitMs());
        vo.setMemoryLimitMb(problem.getMemoryLimitMb());
        vo.setSupportedLanguages(parseLanguages(problem.getSupportedLanguages()));
        vo.setReferenceReady(referenceReady);
        vo.setPublicationStatus(safePublicationStatusForView(problem));
    }

    private void copyDetail(ProblemEntity problem, ProblemDetailVO vo, boolean referenceReady) {
        copySummary(problem, vo, referenceReady);
        if (vo.getTimeLimitMs() != null && vo.getMemoryLimitMb() != null) {
            vo.setLanguageLimits(ExecutionLimits.forLanguages(vo.getSupportedLanguages(), vo.getTimeLimitMs(), vo.getMemoryLimitMb()));
        }
        ProblemStatementFormat format = ProblemStatementFormat.from(problem.getStatementFormat());
        vo.setStatementFormat(format == null ? ProblemStatementFormat.PLAIN : format);
        vo.setStatementContent(problem.getStatementContent() == null ? "" : problem.getStatementContent());
        vo.setDescription(problem.getDescription());
        vo.setInputDescription(problem.getInputDescription());
        vo.setOutputDescription(problem.getOutputDescription());
        vo.setSampleInput(problem.getSampleInput());
        vo.setSampleOutput(problem.getSampleOutput());
        vo.setConstraints(problem.getConstraintsText());
        vo.setArchived(Boolean.TRUE.equals(problem.getArchived()));
        vo.setSamples(effectiveSamples(problem));
    }

    /**
     * Sample display order is independent from the global judge case index.
     * The latter must remain stable because historical submissions refer to it.
     */
    private List<ProblemSampleVO> effectiveSamples(ProblemEntity problem) {
        List<TestCaseEntity> rows = listTestCases(problem.getId()).stream()
                .filter(item -> Boolean.TRUE.equals(item.getSample()))
                .toList();
        if (rows.isEmpty()) {
            if (problem.getSampleInput() == null && problem.getSampleOutput() == null) return List.of();
            ProblemSampleVO legacy = new ProblemSampleVO();
            legacy.setIndex(1);
            legacy.setInputData(problem.getSampleInput() == null ? "" : problem.getSampleInput());
            legacy.setOutputData(problem.getSampleOutput() == null ? "" : problem.getSampleOutput());
            return List.of(legacy);
        }
        List<ProblemSampleVO> result = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            TestCaseEntity row = rows.get(i);
            ProblemSampleVO sample = new ProblemSampleVO();
            sample.setIndex(i + 1);
            sample.setInputData(row.getInputData());
            sample.setOutputData(row.getExpectedOutput());
            result.add(sample);
        }
        return result;
    }

    private List<Language> parseLanguages(String supportedLanguages) {
        if (supportedLanguages == null || supportedLanguages.isBlank()) {
            return List.of();
        }
        return Arrays.stream(supportedLanguages.split(","))
                .map(String::trim)
                .filter(item -> !item.isEmpty())
                .map(Language::valueOf)
                .toList();
    }

    private record ValidatedProblem(
            String problemKey,
            ProblemStatementFormat statementFormat,
            String statementContent,
            String title,
            String description,
            String inputDescription,
            String outputDescription,
            String sampleInput,
            String sampleOutput,
            String constraints,
            long timeLimitMs,
            long memoryLimitMb,
            List<Language> languages
    ) {
    }
}

