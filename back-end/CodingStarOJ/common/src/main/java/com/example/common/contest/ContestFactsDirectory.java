package com.example.common.contest;

import com.example.pojo.dto.ContestAdmissionDTO;
import com.example.pojo.vo.ContestAdmissionVO;
import com.example.pojo.vo.ContestScoringContextVO;

import java.util.Collection;
import java.util.List;
import java.util.Set;

/** Contest-owned facts only; implementations never call public problem/submission details. */
public interface ContestFactsDirectory {
    ContestAdmissionVO admit(Long contestId, ContestAdmissionDTO request);

    Set<Long> hiddenProblemIds(Collection<Long> problemIds);

    List<Long> protectingContestIds(Long problemId);

    List<Long> affectedContestIds(Long problemId);

    ContestScoringContextVO scoringContext(Long contestId, Long problemId);
}
