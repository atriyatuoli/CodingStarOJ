package com.example.problem.mapper;

import com.example.pojo.dto.ProblemUseCommand;
import com.example.pojo.vo.ProblemEvaluationBarrierVO;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface ProblemUseMapper {
    record Head(String operationId, long version, String payload, String state, String error) {}

    int register(@Param("contestId") long contestId, @Param("command") ProblemUseCommand command,
                 @Param("payload") String payload, @Param("now") LocalDateTime now);

    Head lockHead(@Param("contestId") long contestId);

    int replaceHead(@Param("contestId") long contestId, @Param("command") ProblemUseCommand command,
                    @Param("payload") String payload, @Param("now") LocalDateTime now);

    int reject(@Param("contestId") long contestId, @Param("error") String error);

    int recordState(@Param("contestId") long contestId, @Param("state") String state,
                    @Param("now") LocalDateTime now);

    List<Long> problemIds(@Param("contestId") long contestId);

    int insertUse(@Param("contestId") long contestId, @Param("problemId") long problemId,
                  @Param("command") ProblemUseCommand command, @Param("state") String state);

    int deletePending(@Param("contestId") long contestId, @Param("operationId") String operationId);

    int deleteContestUses(@Param("contestId") long contestId);

    List<Long> lockMetadataBlockers(@Param("problemId") long problemId, @Param("now") LocalDateTime now);

    List<Long> lockPendingUses(@Param("problemId") long problemId);

    List<String> lockPendingChanges(@Param("problemId") long problemId);

    ProblemEvaluationBarrierVO evaluationBarrier(@Param("contestId") long contestId);

    List<Long> hiddenProblemIds(@Param("ids") List<Long> ids, @Param("now") LocalDateTime now);
}
