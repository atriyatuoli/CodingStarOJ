package com.example.common.web.exception;

import com.example.common.exception.BusinessException;
import com.example.common.result.Result;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Single translation point from exceptions to the shared {@link Result} envelope.
 *
 * <p>Extending {@link ResponseEntityExceptionHandler} keeps Spring own status codes for the
 * framework-level failures it raises: a non-numeric {@code page}/{@code pageSize} stays a 400,
 * a missing route stays a 404, an unsupported verb stays a 405. Collapsing those into a generic
 * 500 would hide the real answer from the caller.</p>
 */
@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {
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
     * "CONTEST_NOT_FOUND"); they are ours and are passed through unchanged.
     */
    private String messageFor(BusinessException ex) {
        String message = ex.getMessage();
        return message == null ? "" : message;
    }

    /**
     * Replaces the framework default body with the shared {@code Result} envelope while keeping
     * the status Spring resolved. Client errors keep a short, non-revealing reason phrase; server
     * errors are logged here and reported as a generic 500 so an anonymous caller never receives
     * the failing SQL or the connection string.
     */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body,
                                                            HttpHeaders headers,
                                                            HttpStatusCode statusCode,
                                                            WebRequest request) {
        HttpStatus status = HttpStatus.valueOf(statusCode.value());
        if (status.is5xxServerError()) {
            log.error("Unhandled exception", ex);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Result.fail(500, "Internal server error"));
        }
        return ResponseEntity.status(status)
                .body(Result.fail(status.value(), status.getReasonPhrase()));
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
