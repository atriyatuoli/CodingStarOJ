package com.example.problem.ai.task;

import com.example.common.exception.BusinessException;

public class AiTaskBudgetExceededException extends BusinessException {
    public AiTaskBudgetExceededException(String code) { super(409, code); }
}
