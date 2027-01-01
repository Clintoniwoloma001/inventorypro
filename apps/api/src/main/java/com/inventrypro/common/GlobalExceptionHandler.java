package com.inventrypro.common;

import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    public record ErrorBody(String code, String message, Map<String, String> fields, Map<String, Object> details, String errorId) {}

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ErrorBody> api(ApiException e) {
        return body(e.getStatus(), e.getCode(), e.getMessage(), Map.of(), e.getDetails() == null ? Map.of() : e.getDetails());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorBody> invalid(MethodArgumentNotValidException e) {
        Map<String, String> fields = new LinkedHashMap<>();
        e.getBindingResult().getFieldErrors().forEach(f -> fields.putIfAbsent(f.getField(), f.getDefaultMessage()));
        e.getBindingResult().getGlobalErrors().forEach(g -> fields.putIfAbsent(g.getObjectName(), g.getDefaultMessage()));
        return body(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Check the highlighted fields and try again.", fields, Map.of());
    }

    @ExceptionHandler(ConstraintViolationException.class)
    ResponseEntity<ErrorBody> constraint(ConstraintViolationException e) {
        Map<String, String> fields = new LinkedHashMap<>();
        e.getConstraintViolations().forEach(v -> fields.put(v.getPropertyPath().toString(), v.getMessage()));
        return body(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Check the highlighted fields and try again.", fields, Map.of());
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class})
    ResponseEntity<ErrorBody> unreadable(Exception e) {
        log.debug("Unreadable request: {}", e.getMessage());
        return body(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "The request could not be understood.", Map.of(), Map.of());
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ErrorBody> tooLarge(MaxUploadSizeExceededException e) {
        return body(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE", "The file is larger than the allowed size.", Map.of(), Map.of());
    }

    @ExceptionHandler({org.springframework.web.multipart.MultipartException.class, org.springframework.web.multipart.support.MissingServletRequestPartException.class})
    ResponseEntity<ErrorBody> noFile(Exception e) {
        return body(HttpStatus.BAD_REQUEST, "NO_FILE", "Choose a file to send.", Map.of(), Map.of());
    }

    @ExceptionHandler(org.springframework.web.HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ErrorBody> wrongKind(Exception e) {
        return body(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_CONTENT", "This address does not accept that kind of content.", Map.of(), Map.of());
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<ErrorBody> noResource(NoResourceFoundException e) {
        return body(HttpStatus.NOT_FOUND, "NOT_FOUND", "That address does not exist.", Map.of(), Map.of());
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ErrorBody> method(HttpRequestMethodNotSupportedException e) {
        return body(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED", "That action is not supported here.", Map.of(), Map.of());
    }

    @ExceptionHandler(PessimisticLockingFailureException.class)
    ResponseEntity<ErrorBody> locked(PessimisticLockingFailureException e) {
        log.warn("Lock contention: {}", e.getMostSpecificCause().getMessage());
        return body(HttpStatus.CONFLICT, "BUSY_RETRY",
                "Another transaction is updating the same records. Nothing was saved; try again.", Map.of(), Map.of());
    }

    /** Last line of defence: unique keys, tenant-composite foreign keys, CHECK constraints and ledger triggers. */
    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ErrorBody> integrity(DataIntegrityViolationException e) {
        String cause = String.valueOf(e.getMostSpecificCause().getMessage());
        log.warn("Integrity violation: {}", cause);
        if (cause.contains("duplicate key value")) {
            return body(HttpStatus.CONFLICT, "DUPLICATE", "A record with the same details already exists.", Map.of(), Map.of());
        }
        if (cause.contains("foreign key constraint")) {
            return body(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_REFERENCE",
                    "A linked record does not exist or is still in use.", Map.of(), Map.of());
        }
        return body(HttpStatus.UNPROCESSABLE_ENTITY, "RULE_VIOLATION", "The change breaks a data rule and was not saved.", Map.of(), Map.of());
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorBody> unexpected(Exception e) {
        String id = UUID.randomUUID().toString().substring(0, 8);
        log.error("Unexpected error [{}]", id, e);
        return ResponseEntity.status(500).body(new ErrorBody("INTERNAL_ERROR",
                "Something went wrong on our side. Nothing was saved. Quote reference " + id + " to support.", Map.of(), Map.of(), id));
    }

    private ResponseEntity<ErrorBody> body(HttpStatus s, String code, String msg, Map<String, String> fields, Map<String, Object> details) {
        return ResponseEntity.status(s).body(new ErrorBody(code, msg, fields, details, null));
    }
}
