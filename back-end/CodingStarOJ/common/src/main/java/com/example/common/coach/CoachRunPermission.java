package com.example.common.coach;

import cn.hutool.crypto.digest.DigestUtil;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

public record CoachRunPermission(UUID taskId, long userId, long submissionId, long problemId,
                                 String evaluationVersion, String inputDigest) {
    public static CoachRunPermission forInput(UUID taskId, long userId, long submissionId, long problemId,
                                              String evaluationVersion, String input) {
        return new CoachRunPermission(taskId, userId, submissionId, problemId, evaluationVersion,
                DigestUtil.sha256Hex(input.getBytes(StandardCharsets.UTF_8)));
    }
}
