package com.example.server.exception;

import com.example.common.exception.BusinessException;
import com.example.common.result.Result;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {
    /**
     * BusinessException carries the domain error code; the HTTP status mirrors it so clients can
     * branch on either. The body keeps the same code for the existing front-end error mapping.
     */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Result<Void>> handleBusiness(BusinessException ex) {
        HttpStatus status = httpStatusFor(ex.getCode());
        return ResponseEntity.status(status).body(Result.fail(ex.getCode(), messageFor(ex)));
    }

    /** Maps a domain error code onto the nearest standard HTTP status. */
    private HttpStatus httpStatusFor(int code) {
        return switch (code) {
            case 400 -> HttpStatus.BAD_REQUEST;
            case 401 -> HttpStatus.UNAUTHORIZED;
            case 403 -> HttpStatus.FORBIDDEN;
            case 404 -> HttpStatus.NOT_FOUND;
            case 409 -> HttpStatus.CONFLICT;
            case 429 -> HttpStatus.TOO_MANY_REQUESTS;
            case 503 -> HttpStatus.SERVICE_UNAVAILABLE;
            default -> code >= 400 && code < 500 ? HttpStatus.BAD_REQUEST : HttpStatus.INTERNAL_SERVER_ERROR;
        };
    }

    /**
     * Error messages double as the stable error code for contest endpoints (for example
     * "CONTEST_NOT_FOUND"). Only hand back known codes, never arbitrary internal text.
     */
    private String messageFor(BusinessException ex) {
        String message = ex.getMessage();
        return message == null ? "" : message;
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleException(Exception ex) {
        // Never echo ex.getMessage(). /api/problems is anonymous, so a JDBC failure here used to
        // hand an unauthenticated caller the failing SQL statement and the connection string.
        // The detail belongs in the server log, where only the operator sees it.
        log.error("Unhandled exception", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Result.fail(500, "Internal server error"));
    }
}