package com.example.submission;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.example.pojo.entity.SubmissionEntity;
import com.example.pojo.enums.ContestScoringMode;
import com.example.pojo.submission.RejudgeTerminalCommand;
import com.example.submission.dispatch.JudgeDispatchProperties;
import com.example.submission.dispatch.SubmissionDispatchStore;
import com.example.submission.facts.SubmissionRejudgeCommands;
import com.example.submission.mapper.SubmissionMapper;
import com.example.submission.mapper.SubmissionCaseMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Retained round-CAS regressions moved out of the contest owner. */
class SubmissionRejudgeFencingTests {
    private SubmissionMapper submissions;
    private SubmissionCaseMapper cases;
    private SubmissionDispatchStore dispatch;
    private SubmissionRejudgeCommands commands;

    @BeforeEach void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(),""),SubmissionEntity.class);
        submissions=mock(SubmissionMapper.class); cases=mock(SubmissionCaseMapper.class); dispatch=mock(SubmissionDispatchStore.class);
        when(dispatch.lockRejudgeCapacity()).thenReturn(1000);
        commands=new SubmissionRejudgeCommands(submissions,cases,dispatch,new JudgeDispatchProperties());
    }

    private void pendingBatch(long round) {
        var command = command();
        when(submissions.selectRejudgeBatch(command.contestId(), command.problemId(), 0L, Long.MAX_VALUE,
                new JudgeDispatchProperties().getBatchSize())).thenReturn(List.of(row(round)));
    }

    @Test void rejudgeBumpsTheRoundAndQueuesInASingleConditionalUpdate() {
        pendingBatch(3L);
        when(submissions.update(any(),any())).thenReturn(1);
        commands.resetTerminalBatch(command(),0,Long.MAX_VALUE);
        var update=capture();
        assertThat(update.getSqlSegment()).contains("rejudge_round");
        assertThat(update.getParamNameValuePairs().values()).contains(4L);
        assertThat(update.getSqlSet()).contains("status","evaluation_version");
        verify(dispatch).enqueueRejudge(101L,4L);
    }

    @Test void aMissedRoundCasDoesNotDeleteResultsOrDispatchAgain() {
        pendingBatch(5L);
        when(submissions.update(any(),any())).thenReturn(0);
        commands.resetTerminalBatch(command(),0,Long.MAX_VALUE);
        verify(cases,never()).delete(any());
        verify(dispatch,never()).enqueueRejudge(org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyLong());
    }

    @Test void rejudgeReadsTheStoredInitialRound() {
        pendingBatch(0L);
        when(submissions.update(any(),any())).thenReturn(1);
        commands.resetTerminalBatch(command(),0,Long.MAX_VALUE);
        var update=capture();
        update.getSqlSegment();
        assertThat(update.getParamNameValuePairs().values()).contains(1L);
        verify(dispatch).enqueueRejudge(101L,1L);
    }

    @SuppressWarnings({"unchecked","rawtypes"})
    private LambdaUpdateWrapper<SubmissionEntity> capture() {
        ArgumentCaptor<LambdaUpdateWrapper<SubmissionEntity>> captor=ArgumentCaptor.forClass((Class)LambdaUpdateWrapper.class);
        verify(submissions).update(any(),captor.capture()); return captor.getValue();
    }

    private SubmissionEntity row(long round) {
        var row=new SubmissionEntity(); row.setId(101L); row.setRejudgeRound(round); row.setStatus("FINISHED"); return row;
    }

    private RejudgeTerminalCommand command() {
        return new RejudgeTerminalCommand("00000000-0000-0000-0000-000000000001",3L,7L,"a".repeat(64),ContestScoringMode.ICPC,100,1L);
    }
}
