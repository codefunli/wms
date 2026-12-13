package com.wms.common.error;

import org.springframework.http.HttpStatus;

/**
 * Stable error codes returned in the "code" field of every error response (design doc 7.2).
 * The code never changes with the language; title and detail are translated from
 * error.CODE.title / error.CODE.detail in messages_*.properties.
 */
public enum ErrorCode {
    VALIDATION_ERROR(HttpStatus.BAD_REQUEST),
    MALFORMED_REQUEST(HttpStatus.BAD_REQUEST),
    IDEMPOTENCY_KEY_INVALID(HttpStatus.BAD_REQUEST),
    UNSUPPORTED_LOCALE(HttpStatus.BAD_REQUEST),
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED),
    INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED),
    ACCOUNT_LOCKED(HttpStatus.FORBIDDEN),
    FORBIDDEN(HttpStatus.FORBIDDEN),
    WAREHOUSE_FORBIDDEN(HttpStatus.FORBIDDEN),
    NOT_FOUND(HttpStatus.NOT_FOUND),
    CODE_NOT_FOUND(HttpStatus.NOT_FOUND),
    BARCODE_NOT_FOUND(HttpStatus.NOT_FOUND),
    VERSION_CONFLICT(HttpStatus.CONFLICT),
    REQUEST_IN_PROGRESS(HttpStatus.CONFLICT),
    DUPLICATE_CODE(HttpStatus.CONFLICT),
    INVALID_STATE(HttpStatus.CONFLICT),
    EXTERNAL_REF_LOCKED(HttpStatus.CONFLICT),
    WEBHOOK_URL_INVALID(HttpStatus.BAD_REQUEST),
    RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS),
    IN_USE(HttpStatus.CONFLICT),
    APPROVAL_SELF(HttpStatus.UNPROCESSABLE_ENTITY),
    WEAK_PASSWORD(HttpStatus.UNPROCESSABLE_ENTITY),
    WRONG_PASSWORD(HttpStatus.UNPROCESSABLE_ENTITY),
    LAST_ADMIN(HttpStatus.CONFLICT),
    RETURN_EXCEEDS_SHIPPED(HttpStatus.UNPROCESSABLE_ENTITY),
    INSUFFICIENT_STOCK(HttpStatus.UNPROCESSABLE_ENTITY),
    INVALID_QUANTITY(HttpStatus.UNPROCESSABLE_ENTITY),
    LOCATION_BLOCKED(HttpStatus.UNPROCESSABLE_ENTITY),
    LOT_REQUIRED(HttpStatus.UNPROCESSABLE_ENTITY),
    EXPIRY_REQUIRED(HttpStatus.UNPROCESSABLE_ENTITY),
    LOT_EXPIRY_MISMATCH(HttpStatus.UNPROCESSABLE_ENTITY),
    WRONG_PRODUCT(HttpStatus.UNPROCESSABLE_ENTITY),
    WRONG_LOCATION(HttpStatus.UNPROCESSABLE_ENTITY),
    WRONG_LOT(HttpStatus.UNPROCESSABLE_ENTITY),
    OVER_RECEIPT(HttpStatus.UNPROCESSABLE_ENTITY),
    LOCATION_FULL(HttpStatus.UNPROCESSABLE_ENTITY),
    IDEMPOTENCY_KEY_REUSED(HttpStatus.UNPROCESSABLE_ENTITY),
    BULK_LIMIT_EXCEEDED(HttpStatus.UNPROCESSABLE_ENTITY),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR);

    private final HttpStatus status;

    ErrorCode(HttpStatus status) {
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }
}
