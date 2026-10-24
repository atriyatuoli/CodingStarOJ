package com.example.submission.dispatch;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JudgeDispatchProtocolTests {
    @ParameterizedTest
    @ValueSource(strings = {"", "null", "[]", "{}",
            "{\"schemaVersion\":1,\"taskId\":\"------------------------------------\",\"submissionId\":1,\"evaluationRound\":0}",
            "{\"schemaVersion\":18446744073709551617,\"taskId\":\"00000000-0000-0000-0000-000000000001\",\"submissionId\":1,\"evaluationRound\":0}",
            "{\"schemaVersion\":1,\"taskId\":\"00000000-0000-0000-0000-000000000001\",\"submissionId\":1,\"evaluationRound\":0,\"sourceCode\":\"secret\"}"})
    void invalidProtocolMessagesAreRejectedRatherThanRepeatedlyRequeued(String payload) {
        assertThatThrownBy(() -> JudgeDispatchMessage.decode(new JsonMapper(), payload.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
