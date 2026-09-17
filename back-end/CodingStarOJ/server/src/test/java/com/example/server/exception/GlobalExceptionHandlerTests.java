package com.example.server.exception;

import com.example.common.exception.BusinessException;
import com.example.common.result.Result;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GlobalExceptionHandlerTests {
    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    /**
     * /api/problems is anonymous, so whatever this handler returns is readable by anyone. A JDBC
     * failure's message carries the failing statement and the connection string.
     */
    @Test
    void anUnexpectedFailureDoesNotEchoItsOwnMessage() {
        Exception ex = new IllegalStateException(
                "Could not open JDBC Connection for transaction; url=jdbc:mysql://192.168.100.130:3307/codingstaroj?user=root");

        Result<Void> result = handler.handleException(ex).getBody();

        assertThat(handler.handleException(ex).getStatusCode().value()).isEqualTo(500);
        assertThat(result.getCode()).isEqualTo(500);
        assertThat(result.getMessage()).isEqualTo("Internal server error");
        assertThat(result.getMessage()).doesNotContain("192.168.100.130", "jdbc:mysql", "root");
    }

    /** BusinessException messages are ours, written for the user, and must survive intact. */
    @Test
    void businessMessagesAreStillPassedThrough() {
        Result<Void> result = handler.handleBusiness(new BusinessException(403, "Teacher registration is disabled")).getBody();

        assertThat(handler.handleBusiness(new BusinessException(403, "x")).getStatusCode().value()).isEqualTo(403);
        assertThat(result.getCode()).isEqualTo(403);
        assertThat(result.getMessage()).isEqualTo("Teacher registration is disabled");
    }
}
