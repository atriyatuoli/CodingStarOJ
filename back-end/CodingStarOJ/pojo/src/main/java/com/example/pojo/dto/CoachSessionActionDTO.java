package com.example.pojo.dto;

import com.example.pojo.enums.CoachSessionAction;

public record CoachSessionActionDTO(CoachSessionAction action, String requestId, String candidateId) {}
