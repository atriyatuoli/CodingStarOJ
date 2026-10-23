package com.example.server.service;

import com.example.common.exception.BusinessException;
import com.example.pojo.dto.RetrySubmissionDTO;
import com.example.pojo.vo.SubmissionExecutionVO;
import com.example.server.dispatch.JudgeExecutionStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class SubmissionExecutionService {
    private final SubmissionService submissions;
    private final UserService users;
    private final JudgeExecutionStore executions;

    public SubmissionExecutionVO get(Long id) {
        var submission = submissions.getSubmission(id); // Reuse owner/teacher access and fail-closed identity checks.
        return executions.view(id,submission.getEvaluationRound(),users.requireCurrentUser().isTeacher());
    }

    public SubmissionExecutionVO retry(Long id, RetrySubmissionDTO request) {
        var user = users.requireCurrentUser();
        if (!user.isTeacher()) throw new BusinessException(403,"Teacher role required");
        submissions.getSubmission(id);
        executions.retry(id,user.userId(),request);
        return get(id);
    }
}
