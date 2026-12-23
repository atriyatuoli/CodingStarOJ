package com.example.coach.client;

public interface CoachRemote {
    record Topic(long problemId, String statement) {}
    Topic topic(String key);
    record Answer(String message, String idea, String goal, String mode) {}
    record History(String question, String message, String idea, String goal, String evidence) {}
    record ChatRequest(String question, String statement, String sourceCode, String snippet, java.util.List<History> history) {}
    Answer chat(String task, ChatRequest request);
    Submission reference(long id, long user);
    record Submission(long userId, long problemId, String evaluationVersion, String sourceCode, String language) {}
    record Verify(String actualOutput, String expectedOutput, boolean verified, String message) {}
    record Usage(String model, Long inputTokens, Long outputTokens, boolean effective, Boolean ollamaCloud) {}
    record Reply(String message, String candidateInput, Usage usage) {
        public Reply(String message, String candidateInput) { this(message, candidateInput, null); }
    }
    record Step(String action, String statement, String sourceCode, String language, String previousMessage,
                String candidateInput, String actualOutput, String expectedOutput) {}

    Submission submission(long submissionId, long userId);
    record Statement(String text, String distanceVersion) {}
    Statement statement(long problemId, long userId);
    Verify verify(String taskId, long problemId, long submissionId, long userId, String input);
    Reply step(String taskId, Step request);
}
