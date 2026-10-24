package com.example.common.submission;

import com.example.pojo.submission.RejudgeTerminalCommand;
import com.example.pojo.submission.RejudgeReceipt;

public interface SubmissionCommandsDirectory {
    RejudgeReceipt rejudgeTerminal(RejudgeTerminalCommand command);
}
