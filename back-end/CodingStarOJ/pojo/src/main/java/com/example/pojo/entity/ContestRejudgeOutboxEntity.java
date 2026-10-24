package com.example.pojo.entity;

import lombok.Data;

@Data
public class ContestRejudgeOutboxEntity {
    private String id;
    private Long contestId;
    private String payloadJson;
    private Integer attempts;
}
