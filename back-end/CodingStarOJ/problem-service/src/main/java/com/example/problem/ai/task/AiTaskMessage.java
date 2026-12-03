package com.example.problem.ai.task;

import tools.jackson.databind.ObjectMapper;

/** No prompts, source code, hidden cases, credentials or provider configuration in AMQP. */
public record AiTaskMessage(int version, String generationId, String kind) {
    public AiTaskMessage {
        if (version != 1 || generationId == null || kind == null
                || !generationId.matches("(?:tcg|apg)_[A-Za-z0-9]{1,60}")
                || !(kind.equals("INPUT") && generationId.startsWith("tcg_")
                || kind.equals("PROBLEM") && generationId.startsWith("apg_"))) {
            throw new IllegalArgumentException("Invalid AI dispatch identity");
        }
    }

    public static AiTaskMessage decode(ObjectMapper json, byte[] body) {
        try {
            if (body.length > 1024) throw new IllegalArgumentException();
            var node = json.readTree(body);
            if (!node.isObject() || node.size() != 3 || !node.path("version").isInt()
                    || !node.path("generationId").isTextual() || !node.path("kind").isTextual()) {
                throw new IllegalArgumentException();
            }
            return new AiTaskMessage(node.path("version").intValue(), node.path("generationId").asText(), node.path("kind").asText());
        } catch (RuntimeException failure) { throw new IllegalArgumentException("Invalid AI dispatch message"); }
    }
}
