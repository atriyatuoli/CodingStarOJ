package com.example.contest.coordination.contest;

import com.example.pojo.entity.ContestEntity;
import com.example.pojo.entity.ContestProblemEntity;
import java.util.List;
import com.example.pojo.dto.ContestProblemInputDTO;

public record ContestChangeSnapshot(ContestEntity contest, List<ContestProblemEntity> problems,
                                    List<ContestProblemInputDTO> requestedProblems) {
    public ContestChangeSnapshot(ContestEntity contest, List<ContestProblemEntity> problems) { this(contest, problems, null); }
}
