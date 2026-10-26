package com.example.common.problem;

import com.example.pojo.dto.ProblemUseCommand;
import com.example.pojo.vo.ProblemUseReceipt;

public interface ProblemUseDirectory {
    ProblemUseReceipt prepare(Long contestId, ProblemUseCommand command);
    ProblemUseReceipt commit(Long contestId, ProblemUseCommand command);
    ProblemUseReceipt abort(Long contestId, ProblemUseCommand command);
}
