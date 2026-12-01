package com.datamap.v1.exception;

import org.springframework.http.HttpStatus;

/**
 * Closed error code catalogue per API Contract v1.0 Section 8.
 */
public enum V1ErrorCode {
    SESSION_GONE(HttpStatus.NOT_FOUND),
    FILE_NOT_FOUND(HttpStatus.NOT_FOUND),
    ROW_REF_INVALID(HttpStatus.NOT_FOUND),
    EXPORT_NOT_FOUND(HttpStatus.NOT_FOUND),
    TOO_MANY_FILES(HttpStatus.BAD_REQUEST),
    FILE_TYPE_UNSUPPORTED(HttpStatus.UNSUPPORTED_MEDIA_TYPE),
    FILE_TOO_LARGE(HttpStatus.PAYLOAD_TOO_LARGE),
    LIMITS_EXCEEDED(HttpStatus.UNPROCESSABLE_ENTITY),
    MACRO_WORKBOOK_REJECTED(HttpStatus.UNPROCESSABLE_ENTITY),
    PARSE_ERROR(HttpStatus.UNPROCESSABLE_ENTITY),
    STATE_CONFLICT(HttpStatus.CONFLICT),
    REPLAY_FACT_INVALID(HttpStatus.UNPROCESSABLE_ENTITY),
    PURPOSE_INVALID(HttpStatus.UNPROCESSABLE_ENTITY),
    PLAN_INVALID(HttpStatus.UNPROCESSABLE_ENTITY),
    REQUEST_INVALID(HttpStatus.BAD_REQUEST),
    AI_DISABLED(HttpStatus.SERVICE_UNAVAILABLE),
    AI_CONSENT_REQUIRED(HttpStatus.PRECONDITION_REQUIRED),
    AI_AUTH_FAILED(HttpStatus.BAD_GATEWAY),
    AI_MODEL_NOT_FOUND(HttpStatus.BAD_GATEWAY),
    AI_PROVIDER_INVALID_REQUEST(HttpStatus.BAD_GATEWAY),
    AI_PROVIDER_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE),
    AI_RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS),
    AI_INVALID_RESPONSE(HttpStatus.BAD_GATEWAY),
    AI_REQUEST_TOO_LARGE(HttpStatus.PAYLOAD_TOO_LARGE),
    AI_ANALYSIS_FAILED(HttpStatus.BAD_GATEWAY),
    INTERNAL(HttpStatus.INTERNAL_SERVER_ERROR);

    private final HttpStatus status;

    V1ErrorCode(HttpStatus status) {
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
