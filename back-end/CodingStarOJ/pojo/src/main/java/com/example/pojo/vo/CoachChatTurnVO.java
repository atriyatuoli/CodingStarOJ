package com.example.pojo.vo;

import com.example.pojo.dto.CoachChatAskDTO;

public record CoachChatTurnVO(long seq, CoachChatAskDTO ask, String status,
                              String message, String idea, String goal, String mode) {}
