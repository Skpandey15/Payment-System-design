package com.paygate.shared;

/** A refusal the caller should hear about. The detail is sent to them, so put no secret in it. */
public class DomainException extends RuntimeException {

    private final ErrorCode code;

    public DomainException(ErrorCode code, String detail) {
        super(detail);
        this.code = code;
    }

    public ErrorCode code() {
        return code;
    }
}
