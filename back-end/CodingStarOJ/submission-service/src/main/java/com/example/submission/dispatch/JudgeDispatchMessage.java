package com.example.submission.dispatch;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Public AMQP v1 contract. Deliberately contains no source, inputs or expected answers. */
public record JudgeDispatchMessage(int schemaVersion, String taskId, long submissionId, long evaluationRound) {
    public static JudgeDispatchMessage decode(ObjectMapper mapper, byte[] body) {
        if (body.length > 1024) throw new IllegalArgumentException("Dispatch message too large");
        try {
            var node = mapper.readTree(body);
            if (node == null || !node.isObject() || node.size() != 4 || !node.path("schemaVersion").isIntegralNumber()
                    || !node.path("schemaVersion").canConvertToInt()
                    || node.path("schemaVersion").longValue() != 1 || !node.path("taskId").isString()
                    || !node.path("taskId").stringValue().matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
                    || !node.path("submissionId").isIntegralNumber() || !node.path("submissionId").canConvertToLong()
                    || node.path("submissionId").longValue() < 1
                    || !node.path("evaluationRound").isIntegralNumber() || !node.path("evaluationRound").canConvertToLong()
                    || node.path("evaluationRound").longValue() < 0) {
                throw new IllegalArgumentException("Invalid dispatch message");
            }
            return new JudgeDispatchMessage(1, node.path("taskId").stringValue(),
                    node.path("submissionId").longValue(), node.path("evaluationRound").longValue());
        } catch (JacksonException ex) {
            throw new IllegalArgumentException("Invalid dispatch JSON");
        }
    }
}
