package com.example.server.service.impl;

import com.example.common.exception.BusinessException;
import com.example.common.properties.JudgeProperties;
import com.example.common.problem.ProblemEvaluationDirectory;
import com.example.pojo.dto.MySubmissionQueryDTO;
import com.example.pojo.dto.SubmissionSummaryRow;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.enums.Language;
import com.example.pojo.enums.SubmissionStatus;
import com.example.pojo.enums.UserRole;
import com.example.pojo.enums.Verdict;
import com.example.pojo.vo.MySubmissionPageVO;
import com.example.common.web.auth.CurrentUser;
import com.example.server.mapper.ContestMapper;
import com.example.server.mapper.ContestProblemMapper;
import com.example.server.mapper.SubmissionCaseMapper;
import com.example.server.mapper.SubmissionMapper;
import com.example.server.service.ContestRegistrationService;
import com.example.server.service.ContestVisibilityService;
import com.example.server.service.JudgeService;
import com.example.server.service.ProblemService;
import com.example.server.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.ExecutorService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * “我的提交”必须对每个角色都只返回本人的记录。教师在这里唯一的特殊待遇是“可以看别人的
 * 详情”，那属于 {@code getSubmission}；一旦这条列表复用了 {@code listRecent} 的教师分支，
 * 教师账号就会把全平台提交当成自己的历史，所以每个用例都钉住传给 Mapper 的 user_id。
 *
 * <p>这些测试用 Mockito 固定 Mapper 的行为，因此只能证明服务层的过滤与分页算术；
 * SQL 本身（动态条件、排序、绑定方式）由 {@code SubmissionMapperXmlTests} 覆盖。</p>
 */
class SubmissionServiceImplMySubmissionsTests {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 9, 21, 12, 0);
    private static final Long STUDENT_ID = 10L;
    private static final Long TEACHER_ID = 20L;

    private static final CurrentUser STUDENT = new CurrentUser(STUDENT_ID, "student", "学生", UserRole.STUDENT);
    private static final CurrentUser TEACHER = new CurrentUser(TEACHER_ID, "teacher", "教师", UserRole.TEACHER);

    private SubmissionMapper submissionMapper;
    private SubmissionCaseMapper submissionCaseMapper;
    private UserService userService;
    private SubmissionServiceImpl service;

    @BeforeEach
    void setUp() {
        submissionMapper = mock(SubmissionMapper.class);
        submissionCaseMapper = mock(SubmissionCaseMapper.class);
        userService = mock(UserService.class);
        service = new SubmissionServiceImpl(
                submissionMapper,
                submissionCaseMapper,
                mock(ProblemService.class),
                userService,
                mock(JudgeService.class),
                mock(ExecutorService.class),
                new JudgeProperties(),
                mock(ContestMapper.class),
                mock(ContestProblemMapper.class),
                mock(ContestRegistrationService.class),
                mock(ContestVisibilityService.class),
                Clock.fixed(NOW.atZone(ZONE).toInstant(), ZONE),
                mock(ProblemEvaluationDirectory.class)
        );
    }

    @Test
    void studentQueriesOnlyTheirOwnRows() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(submissionMapper.countMine(any(), any(), any(), any())).thenReturn(0L);

        service.listMine(new MySubmissionQueryDTO());

        verify(submissionMapper).countMine(eq(STUDENT_ID), isNull(), isNull(), isNull());
    }

    /** 教师同样只用本人的 user_id，绝不退化成“全平台最近提交”。 */
    @Test
    void teacherQueriesOnlyTheirOwnRowsToo() {
        when(userService.requireCurrentUser()).thenReturn(TEACHER);
        when(submissionMapper.countMine(any(), any(), any(), any())).thenReturn(0L);

        service.listMine(new MySubmissionQueryDTO());

        verify(submissionMapper).countMine(eq(TEACHER_ID), isNull(), isNull(), isNull());
        verify(submissionMapper, never()).selectMinePage(any(), any(), any(), any(), anyInt(), anyLong());
    }

    @Test
    void anonymousCallerIsRejected() {
        when(userService.requireCurrentUser())
                .thenThrow(new BusinessException(401, "Not logged in"));

        assertThatThrownBy(() -> service.listMine(new MySubmissionQueryDTO()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(401));
        verifyNoInteractions(submissionMapper);
    }

    @Test
    void defaultsArePageOneAndTwentyRows() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(submissionMapper.countMine(any(), any(), any(), any())).thenReturn(45L);
        when(submissionMapper.selectMinePage(any(), any(), any(), any(), anyInt(), anyLong()))
                .thenReturn(List.of(row(50L, "a-plus-b", NOW)));

        MySubmissionPageVO result = service.listMine(new MySubmissionQueryDTO());

        assertThat(result.getPage()).isEqualTo(1);
        assertThat(result.getPageSize()).isEqualTo(20);
        assertThat(result.getTotal()).isEqualTo(45L);
        assertThat(result.getTotalPages()).isEqualTo(3);
        verify(submissionMapper).selectMinePage(eq(STUDENT_ID), isNull(), isNull(), isNull(), eq(20), eq(0L));
    }

    /** 契约允许 query 为 null 时使用默认值，而不是抛 NPE。 */
    @Test
    void nullQueryFallsBackToDefaults() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(submissionMapper.countMine(any(), any(), any(), any())).thenReturn(0L);

        MySubmissionPageVO result = service.listMine(null);

        assertThat(result.getPage()).isEqualTo(1);
        assertThat(result.getPageSize()).isEqualTo(20);
        assertThat(result.getItems()).isEmpty();
    }

    @Test
    void pageZeroIsRejected() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        MySubmissionQueryDTO query = new MySubmissionQueryDTO();
        query.setPage(0);

        assertThatThrownBy(() -> service.listMine(query))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));
        verifyNoInteractions(submissionMapper);
    }

    @Test
    void negativePageIsRejected() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        MySubmissionQueryDTO query = new MySubmissionQueryDTO();
        query.setPage(-3);

        assertThatThrownBy(() -> service.listMine(query))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));
    }

    @Test
    void pageSizeOutsideOneToHundredIsRejected() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        MySubmissionQueryDTO tooLarge = new MySubmissionQueryDTO();
        tooLarge.setPageSize(101);
        MySubmissionQueryDTO zero = new MySubmissionQueryDTO();
        zero.setPageSize(0);

        assertThatThrownBy(() -> service.listMine(tooLarge))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));
        assertThatThrownBy(() -> service.listMine(zero))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));
        verifyNoInteractions(submissionMapper);
    }

    @Test
    void oneHundredRowsPerPageIsAccepted() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(submissionMapper.countMine(any(), any(), any(), any())).thenReturn(0L);
        MySubmissionQueryDTO query = new MySubmissionQueryDTO();
        query.setPageSize(100);

        assertThat(service.listMine(query).getPageSize()).isEqualTo(100);
    }

    @Test
    void unknownLanguageIsRejected() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        MySubmissionQueryDTO query = new MySubmissionQueryDTO();
        query.setLanguage("PYTHON3");

        assertThatThrownBy(() -> service.listMine(query))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));
        verifyNoInteractions(submissionMapper);
    }

    @Test
    void unknownVerdictIsRejected() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        MySubmissionQueryDTO query = new MySubmissionQueryDTO();
        query.setVerdict("ALMOST_ACCEPTED");

        assertThatThrownBy(() -> service.listMine(query))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));
    }

    /** 超过 problem_key 列宽的筛选值不可能命中任何行，按参数错误处理而不是静默查空。 */
    @Test
    void overlongProblemKeyIsRejected() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        MySubmissionQueryDTO query = new MySubmissionQueryDTO();
        query.setProblemId("a".repeat(65));

        assertThatThrownBy(() -> service.listMine(query))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));
        verifyNoInteractions(submissionMapper);
    }

    @Test
    void blankFiltersAreNormalizedToNoFilter() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(submissionMapper.countMine(any(), any(), any(), any())).thenReturn(0L);
        MySubmissionQueryDTO query = new MySubmissionQueryDTO();
        query.setProblemId("   ");
        query.setLanguage("");
        query.setVerdict("  ");

        service.listMine(query);

        verify(submissionMapper).countMine(eq(STUDENT_ID), isNull(), isNull(), isNull());
    }

    @Test
    void filtersAreTrimmedAndForwardedToBothQueries() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(submissionMapper.countMine(any(), any(), any(), any())).thenReturn(1L);
        when(submissionMapper.selectMinePage(any(), any(), any(), any(), anyInt(), anyLong()))
                .thenReturn(List.of(row(50L, "a-plus-b", NOW)));
        MySubmissionQueryDTO query = new MySubmissionQueryDTO();
        query.setProblemId("  a-plus-b  ");
        query.setLanguage(" CPP17 ");
        query.setVerdict(" ACCEPTED ");

        MySubmissionPageVO result = service.listMine(query);

        // 统计与分页使用完全相同的过滤条件，否则 total 与行数会互相矛盾。
        verify(submissionMapper).countMine(eq(STUDENT_ID), eq("a-plus-b"), eq("CPP17"), eq("ACCEPTED"));
        verify(submissionMapper).selectMinePage(eq(STUDENT_ID), eq("a-plus-b"), eq("CPP17"), eq("ACCEPTED"), eq(20), eq(0L));
        assertThat(result.getTotal()).isEqualTo(1L);
    }

    /**
     * 大页码下 (page - 1) * pageSize 会溢出成负数，OFFSET 负数直接是 SQL 错误。
     * offset 必须是 long 乘法，这里在越界判定之前就已经算出来了。
     */
    @Test
    void offsetIsComputedAsLongWithoutOverflow() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        // 总数远大于 offset，避免落入“越界页直接返回空列表”的分支，才能真正看到 offset。
        when(submissionMapper.countMine(any(), any(), any(), any())).thenReturn(Long.MAX_VALUE);
        when(submissionMapper.selectMinePage(any(), any(), any(), any(), anyInt(), anyLong()))
                .thenReturn(List.of(row(1L, "a-plus-b", NOW)));
        MySubmissionQueryDTO query = new MySubmissionQueryDTO();
        query.setPage(Integer.MAX_VALUE);
        query.setPageSize(100);

        service.listMine(query);

        ArgumentCaptor<Long> offset = ArgumentCaptor.forClass(Long.class);
        verify(submissionMapper).selectMinePage(eq(STUDENT_ID), isNull(), isNull(), isNull(), eq(100), offset.capture());
        assertThat(offset.getValue()).isEqualTo((long) (Integer.MAX_VALUE - 1) * 100);
        // int 乘法在这里会溢成负数；long 结果必须为正。
        assertThat(offset.getValue()).isPositive();
    }

    @Test
    void emptyResultReportsZeroTotalsAndKeepsTheRequestedPage() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(submissionMapper.countMine(any(), any(), any(), any())).thenReturn(0L);

        MySubmissionPageVO result = service.listMine(new MySubmissionQueryDTO());

        assertThat(result.getItems()).isEmpty();
        assertThat(result.getTotal()).isZero();
        assertThat(result.getTotalPages()).isZero();
    }

    /** 越界页返回空列表和真实总数，不报错、也不在服务端改写页码。 */
    @Test
    void pagePastTheEndReturnsAnEmptySliceWithTheRealTotal() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(submissionMapper.countMine(any(), any(), any(), any())).thenReturn(25L);
        MySubmissionQueryDTO query = new MySubmissionQueryDTO();
        query.setPage(9);

        MySubmissionPageVO result = service.listMine(query);

        assertThat(result.getItems()).isEmpty();
        assertThat(result.getPage()).isEqualTo(9);
        assertThat(result.getTotal()).isEqualTo(25L);
        assertThat(result.getTotalPages()).isEqualTo(2);
        verify(submissionMapper, never()).selectMinePage(any(), any(), any(), any(), anyInt(), anyLong());
    }

    /** 最后一页不满一页时仍要返回剩下的几条。 */
    @Test
    void partialLastPageIsReturnedAndTotalPagesRoundsUp() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(submissionMapper.countMine(any(), any(), any(), any())).thenReturn(25L);
        when(submissionMapper.selectMinePage(any(), any(), any(), any(), anyInt(), anyLong()))
                .thenReturn(List.of(row(1L, "a-plus-b", NOW), row(2L, "a-plus-b", NOW)));
        MySubmissionQueryDTO query = new MySubmissionQueryDTO();
        query.setPage(2);

        MySubmissionPageVO result = service.listMine(query);

        assertThat(result.getTotalPages()).isEqualTo(2);
        assertThat(result.getItems()).hasSize(2);
        verify(submissionMapper).selectMinePage(eq(STUDENT_ID), isNull(), isNull(), isNull(), eq(20), eq(20L));
    }

    /** 对外 problemId 是字符串题目编号，不是 oj_submission.problem_id 这个数值主键。 */
    @Test
    void problemIdComesFromProblemKeyNotTheNumericPrimaryKey() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(submissionMapper.countMine(any(), any(), any(), any())).thenReturn(1L);
        when(submissionMapper.selectMinePage(any(), any(), any(), any(), anyInt(), anyLong()))
                .thenReturn(List.of(row(77L, "two-sum", NOW)));

        MySubmissionPageVO result = service.listMine(new MySubmissionQueryDTO());

        assertThat(result.getItems().get(0).getProblemId()).isEqualTo("two-sum");
        assertThat(result.getItems().get(0).getSubmissionId()).isEqualTo(77L);
    }

    @Test
    void summaryKeepsStatusAndVerdictDistinct() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(submissionMapper.countMine(any(), any(), any(), any())).thenReturn(1L);
        when(submissionMapper.selectMinePage(any(), any(), any(), any(), anyInt(), anyLong()))
                .thenReturn(List.of(row(77L, "two-sum", NOW)));

        var item = service.listMine(new MySubmissionQueryDTO()).getItems().get(0);

        assertThat(item.getStatus()).isEqualTo(SubmissionStatus.FINISHED);
        assertThat(item.getVerdict()).isEqualTo(Verdict.WRONG_ANSWER);
        assertThat(item.getLanguage()).isEqualTo(Language.JAVA21);
        assertThat(item.getCreatedAt()).isEqualTo(NOW);
    }

    /** 列表只读摘要列，绝不能去查测试点：期望输出就是答案。 */
    @Test
    void listNeverTouchesTheTestCaseMapper() {
        when(userService.requireCurrentUser()).thenReturn(STUDENT);
        when(submissionMapper.countMine(any(), any(), any(), any())).thenReturn(1L);
        when(submissionMapper.selectMinePage(any(), any(), any(), any(), anyInt(), anyLong()))
                .thenReturn(List.of(row(77L, "two-sum", NOW)));

        service.listMine(new MySubmissionQueryDTO());

        verifyNoInteractions(submissionCaseMapper);
    }

    private SubmissionSummaryRow row(Long id, String problemKey, LocalDateTime createdAt) {
        SubmissionSummaryRow row = new SubmissionSummaryRow();
        row.setSubmissionId(id);
        row.setProblemId(problemKey);
        row.setLanguage(Language.JAVA21.name());
        row.setStatus(SubmissionStatus.FINISHED.name());
        row.setVerdict(Verdict.WRONG_ANSWER.name());
        row.setCreatedAt(createdAt);
        return row;
    }
}
