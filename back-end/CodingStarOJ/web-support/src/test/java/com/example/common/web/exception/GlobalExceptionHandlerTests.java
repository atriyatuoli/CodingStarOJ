package com.example.common.web.exception;

import com.example.common.exception.BusinessException;
import com.example.common.result.Result;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

class GlobalExceptionHandlerTests {
    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    /**
     * /api/problems is anonymous, so whatever this handler returns is readable by anyone. A JDBC
     * failure message carries the failing statement and the connection string.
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

    /**
     * A 5xx the framework asks us to render is still ours: log the detail, answer generically, and
     * never hand the exception message to the caller.
     */
    @Test
    void frameworkServerErrorsStayGenericAndDoNotLeakTheirMessage() {
        ResponseEntity<Object> response = handler.handleExceptionInternal(
                new IllegalStateException("jdbc:mysql://192.168.100.130:3307/codingstaroj?user=root"),
                null, new HttpHeaders(), HttpStatus.INTERNAL_SERVER_ERROR, null);

        assertThat(response.getStatusCode().value()).isEqualTo(500);
        Result<?> result = (Result<?>) response.getBody();
        assertThat(result.getCode()).isEqualTo(500);
        assertThat(result.getMessage()).isEqualTo("Internal server error");
    }

    /**
     * Spring resolves the status for framework-level client errors and the handler must keep it.
     * The spec requires a non-numeric page/pageSize to answer 400, a missing route 404 and an
     * unsupported verb 405; folding any of these into a generic 500 hides the real answer.
     */
    @Test
    void frameworkClientErrorsKeepTheirOwnStatusInsteadOfBecomingFiveHundred() {
        assertThat(render(HttpStatus.BAD_REQUEST).getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void missingRouteStaysNotFound() {
        assertThat(render(HttpStatus.NOT_FOUND).getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void unsupportedMethodStaysMethodNotAllowed() {
        assertThat(render(HttpStatus.METHOD_NOT_ALLOWED).getStatusCode().value()).isEqualTo(405);
    }

    /** Client-error bodies carry the status as the code and never the exception message. */
    @Test
    void frameworkClientErrorBodiesDoNotEchoTheExceptionMessage() {
        ResponseEntity<Object> response = handler.handleExceptionInternal(
                new IllegalStateException("internal detail: page=abc"),
                null, new HttpHeaders(), HttpStatus.BAD_REQUEST, null);

        Result<?> result = (Result<?>) response.getBody();
        assertThat(result.getCode()).isEqualTo(400);
        assertThat(result.getMessage()).doesNotContain("page=abc");
    }

    private ResponseEntity<Object> render(HttpStatus status) {
        return handler.handleExceptionInternal(
                new IllegalStateException("framework failure"),
                null, new HttpHeaders(), status, null);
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
