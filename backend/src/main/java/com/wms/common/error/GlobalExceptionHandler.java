package com.wms.common.error;

import com.wms.common.i18n.Messages;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Maps every error to RFC 7807 with an extra stable "code" field.
 * title, detail and errors[].message follow the request language (Accept-Language).
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final Messages messages;
    private final MessageSource messageSource;

    public GlobalExceptionHandler(Messages messages, MessageSource messageSource) {
        this.messages = messages;
        this.messageSource = messageSource;
    }

    public ProblemDetail problem(ErrorCode code, Object... args) {
        ProblemDetail pd = ProblemDetail.forStatus(code.status());
        pd.setType(URI.create("https://wms.local/errors/" + code.name()));
        pd.setTitle(messages.get("error." + code.name() + ".title"));
        pd.setDetail(messages.get("error." + code.name() + ".detail", args));
        pd.setProperty("code", code.name());
        return pd;
    }

    @ExceptionHandler(ApiException.class)
    public ProblemDetail handleApi(ApiException ex) {
        return problem(ex.code(), ex.args());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidation(MethodArgumentNotValidException ex) {
        ProblemDetail pd = problem(ErrorCode.VALIDATION_ERROR, ex.getErrorCount());
        List<Map<String, String>> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> Map.of(
                        "field", fe.getField(),
                        "message", messageSource.getMessage(fe, LocaleContextHolder.getLocale())))
                .toList();
        pd.setProperty("errors", errors);
        return pd;
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail handleUnreadable(HttpMessageNotReadableException ex) {
        return problem(ErrorCode.MALFORMED_REQUEST);
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ProblemDetail handleOptimisticLock(OptimisticLockingFailureException ex) {
        return problem(ErrorCode.VERSION_CONFLICT);
    }

    /** Deleting a row that other rows still reference (FK violation). Unique violations are checked up front by services. */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ProblemDetail handleIntegrity(DataIntegrityViolationException ex) {
        log.warn("Integrity violation: {}", ex.getMostSpecificCause().getMessage());
        return problem(ErrorCode.IN_USE);
    }

    @ExceptionHandler({AccessDeniedException.class, AuthorizationDeniedException.class})
    public ProblemDetail handleDenied(RuntimeException ex) {
        return problem(ErrorCode.FORBIDDEN);
    }

    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnexpected(Exception ex) {
        log.error("Unhandled error", ex);
        return problem(ErrorCode.INTERNAL_ERROR);
    }
}
