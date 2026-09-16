package com.example.server.exception;

import com.example.common.exception.BusinessException;
import com.example.common.result.Result;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {
    /** BusinessException messages are written by us and are safe to hand back to the caller. */
    @ExceptionHandler(BusinessException.class)
    @ResponseStatus(HttpStatus.OK)
    public Result<Void> handleBusiness(BusinessException ex) {
        return Result.fail(ex.getCode(), ex.getMessage());
    }

    @ExceptionHandler(Exception.class)
    @ResponseStatus(HttpStatus.OK)
    public Result<Void> handleException(Exception ex) {
        // Never echo ex.getMessage(). /api/problems is anonymous, so a JDBC failure here used to
        // hand an unauthenticated caller the failing SQL statement and the connection string.
        // The detail belongs in the server log, where only the operator sees it.
        log.error("Unhandled exception", ex);
        return Result.fail(500, "Internal server error");
    }
}