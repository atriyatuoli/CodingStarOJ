package com.example.pojo.dto;

public record CoachChatCreateDTO(String problemKey, boolean consent, String providerDisclosure, String requestId) {
    public CoachChatCreateDTO(String problemKey, boolean consent, String providerDisclosure) {
        this(problemKey, consent, providerDisclosure, null);
    }
}
