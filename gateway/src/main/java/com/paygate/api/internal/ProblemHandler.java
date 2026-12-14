package com.paygate.api.internal;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.paygate.shared.DomainException;
import com.paygate.shared.ErrorCode;
import java.util.Locale;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** One shape for every error: application/problem+json with a stable code (RFC 9457). */
@RestControllerAdvice
class ProblemHandler extends ResponseEntityExceptionHandler {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Problem(String type, String title, int status, String code, String detail) {
    }

    @ExceptionHandler(DomainException.class)
    ResponseEntity<Object> refused(DomainException e) {
        HttpStatus status = switch (e.code()) {      // no default: a new code must be placed here
            case INVALID_REQUEST -> HttpStatus.BAD_REQUEST;
            case UNAUTHORIZED -> HttpStatus.UNAUTHORIZED;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case RECEIPT_CONFLICT -> HttpStatus.UNPROCESSABLE_CONTENT;
        };
        return problem(status, e.code(), e.getMessage(), new HttpHeaders());
    }

    /** Spring's own refusals (bad JSON, unknown path, wrong content type) get the same shape. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception e, Object body, HttpHeaders headers,
                                                             HttpStatusCode status, WebRequest request) {
        // reading a request body runs CreateOrder's checks, which arrive here wrapped
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof DomainException refusal) {
                return refused(refusal);
            }
        }
        if (status.is5xxServerError()) {
            return super.handleExceptionInternal(e, body, headers, status, request);
        }
        // the parser's own message can quote the request, so it is not passed on
        return switch (status.value()) {
            case 404 -> problem(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, null, headers);
            case 405 -> problem(HttpStatus.METHOD_NOT_ALLOWED, ErrorCode.INVALID_REQUEST, null, headers);
            default -> problem(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_REQUEST,
                    "The request could not be read", headers);
        };
    }

    private static ResponseEntity<Object> problem(HttpStatus status, ErrorCode code, String detail,
                                                  HttpHeaders headers) {
        return ResponseEntity.status(status)
                .headers(headers)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(new Problem("about:blank", status.getReasonPhrase(), status.value(),
                        code.name().toLowerCase(Locale.ROOT), detail));
    }
}
