package com.example.pojo.vo;

import java.time.LocalDateTime;

/** accepted != effective: public management state contains no private command payload. */
public record ContestOperationVO(String operationId, long version, String kind, String state,
                                 boolean effective, String error, LocalDateTime createdAt, LocalDateTime updatedAt) {
    public boolean pending() { return !"APPLIED".equals(state) && !"FAILED".equals(state); }
}
