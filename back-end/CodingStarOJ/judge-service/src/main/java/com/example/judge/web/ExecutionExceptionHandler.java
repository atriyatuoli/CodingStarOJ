package com.example.judge.web;

import com.example.common.result.Result;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ExecutionExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ExecutionExceptionHandler.class);

    @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class})
    public ResponseEntity<Result<Void>> invalid(Exception ex) {
        return ResponseEntity.badRequest().body(Result.fail(400, "Invalid execution request"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> unavailable(Exception ex) {
        log.warn("Execution request failed: type={}", ex.getClass().getSimpleName());
        return ResponseEntity.status(503).body(Result.fail(503, "Execution unavailable"));
    }
}
