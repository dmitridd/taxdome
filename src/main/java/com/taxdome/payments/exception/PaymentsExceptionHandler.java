package com.taxdome.payments.exception;

import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.core.MethodParameter;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.Errors;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Extends {@link ResponseEntityExceptionHandler} so that all standard MVC errors (malformed JSON, wrong content
 * type, ...) are rendered as RFC 9457 problem details, just like the domain errors below.
 */
@Slf4j
@RestControllerAdvice
public class PaymentsExceptionHandler extends ResponseEntityExceptionHandler {

    /**
     * {@code @Valid} body failures when no other parameter of the handler carries constraints.
     */
    @Override
    protected @Nullable ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<Map<String, String>> errors = new ArrayList<>();
        addErrors(errors, ex.getBindingResult());
        return handleExceptionInternal(ex, validationProblem(ex.getBody(), errors), headers, status, request);
    }

    /**
     * Method validation: raised instead of the above when a handler parameter itself carries constraints (such as
     * the {@code Idempotency-Key} header). Covers both the header and the {@code @Valid} body.
     */
    @Override
    protected @Nullable ResponseEntity<Object> handleHandlerMethodValidationException(
            HandlerMethodValidationException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<Map<String, String>> errors = new ArrayList<>();
        for (ParameterValidationResult result : ex.getParameterValidationResults()) {
            if (result instanceof ParameterErrors parameterErrors) {
                addErrors(errors, parameterErrors);
            } else {
                String name = parameterName(result.getMethodParameter());
                result.getResolvableErrors().forEach(e -> errors.add(error(name, e.getDefaultMessage())));
            }
        }
        return handleExceptionInternal(ex, validationProblem(ex.getBody(), errors), headers, status, request);
    }

    @ExceptionHandler(FirmNotFoundException.class)
    ProblemDetail firmNotFound(FirmNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "firm-not-found", "Firm not found", e.getMessage());
    }

    @ExceptionHandler(IdempotencyKeyInProgressException.class)
    ResponseEntity<ProblemDetail> idempotencyKeyInProgress(IdempotencyKeyInProgressException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .header(HttpHeaders.RETRY_AFTER, "1")
                .body(problem(HttpStatus.CONFLICT, "idempotency-key-in-progress", "Request in progress",
                        e.getMessage()));
    }

    /**
     * Another request held the same firm row (or idempotency key) for longer than the DB lock timeout. Nothing was
     * written, so it is safe for the client to retry.
     */
    @ExceptionHandler(PessimisticLockingFailureException.class)
    ResponseEntity<ProblemDetail> lockTimeout(PessimisticLockingFailureException e) {
        log.warn("Bulk payment could not acquire locks in time", e);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, "1")
                .body(problem(HttpStatus.SERVICE_UNAVAILABLE, "busy", "Firm balance is busy",
                        "Too many concurrent payments for the same firm, please retry"));
    }

    // ------------------------------------------------------------------------------------------------ helpers

    /** e.g. {@code {"field": "paymentDetails[1].amount", "message": "must be greater than 0"}} */
    private static void addErrors(List<Map<String, String>> errors, Errors source) {
        source.getFieldErrors().forEach(e -> errors.add(error(e.getField(), e.getDefaultMessage())));
        source.getGlobalErrors().forEach(e -> errors.add(error(e.getObjectName(), e.getDefaultMessage())));
    }

    private static ProblemDetail validationProblem(ProblemDetail body, List<Map<String, String>> errors) {
        body.setType(URI.create("urn:taxdome:payments:invalid-request"));
        body.setTitle("Invalid payment request");
        body.setDetail("Request validation failed");
        errors.sort(Comparator.comparing(e -> e.get("field")));
        body.setProperty("errors", errors);
        return body;
    }

    private static Map<String, String> error(String field, @Nullable String message) {
        return Map.of("field", field, "message", message == null ? "invalid" : message);
    }

    private static String parameterName(MethodParameter parameter) {
        RequestHeader header = parameter.getParameterAnnotation(RequestHeader.class);
        if (header != null && !header.name().isEmpty()) {
            return header.name();
        }
        String name = parameter.getParameterName();
        return name == null ? "arg" + parameter.getParameterIndex() : name;
    }

    private static ProblemDetail problem(HttpStatus status, String type, String title, String detail) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, detail);
        pd.setType(URI.create("urn:taxdome:payments:" + type));
        pd.setTitle(title);
        return pd;
    }
}
