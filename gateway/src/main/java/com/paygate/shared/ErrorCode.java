package com.paygate.shared;

/** The codes in api/openapi.yaml. The api module decides the HTTP status for each. */
public enum ErrorCode {
    INVALID_REQUEST,
    UNAUTHORIZED,
    NOT_FOUND,
    RECEIPT_CONFLICT
}
