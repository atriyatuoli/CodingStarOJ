package com.example.common.submission;

import com.example.pojo.submission.EvaluationChangeCommand;
import com.example.pojo.submission.EvaluationChangeReceipt;

public interface SubmissionEvaluationChangesDirectory {
    EvaluationChangeReceipt prepare(EvaluationChangeCommand command);
    EvaluationChangeReceipt commit(EvaluationChangeCommand command);
    EvaluationChangeReceipt status(EvaluationChangeCommand command);
}
