package com.wms.common.error;

import com.wms.common.i18n.Messages;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Path;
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
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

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

    /** Constraints on @RequestParam / @PathVariable (method validation), e.g. qty must be > 0. */
    @ExceptionHandler(ConstraintViolationException.class)
    public ProblemDetail handleConstraint(ConstraintViolationException ex) {
        List<Map<String, String>> errors = ex.getConstraintViolations().stream()
                .map(v -> Map.of("field", lastNode(v.getPropertyPath()), "message", v.getMessage()))
                .toList();
        ProblemDetail pd = problem(ErrorCode.VALIDATION_ERROR, errors.size());
        pd.setProperty("errors", errors);
        return pd;
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ProblemDetail handleMethodValidation(HandlerMethodValidationException ex) {
        List<Map<String, String>> errors = ex.getParameterValidationResults().stream()
                .flatMap(r -> r.getResolvableErrors().stream().map(e -> Map.of(
                        "field", String.valueOf(r.getMethodParameter().getParameterName()),
                        "message", messageSource.getMessage(e, LocaleContextHolder.getLocale()))))
                .toList();
        ProblemDetail pd = problem(ErrorCode.VALIDATION_ERROR, errors.size());
        pd.setProperty("errors", errors);
        return pd;
    }

    @ExceptionHandler({MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class})
    public ProblemDetail handleBadParam(Exception ex) {
        return problem(ErrorCode.MALFORMED_REQUEST);
    }

    private static String lastNode(Path path) {
        String name = "";
        for (Path.Node n : path) {
            name = n.getName();
        }
        return name;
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

    /** A path no API serves: the client's mistake, not a server failure. */
    @ExceptionHandler({org.springframework.web.servlet.resource.NoResourceFoundException.class,
            org.springframework.web.servlet.NoHandlerFoundException.class})
    public ProblemDetail handleNoEndpoint(Exception ex, jakarta.servlet.http.HttpServletRequest request) {
        return problem(ErrorCode.ENDPOINT_NOT_FOUND, request.getMethod(), request.getRequestURI());
    }

    @ExceptionHandler(org.springframework.web.HttpRequestMethodNotSupportedException.class)
    public ProblemDetail handleMethod(org.springframework.web.HttpRequestMethodNotSupportedException ex) {
        java.util.Set<org.springframework.http.HttpMethod> allowed = ex.getSupportedHttpMethods();
        return problem(ErrorCode.METHOD_NOT_ALLOWED, ex.getMethod(),
                allowed == null ? "" : allowed.stream().map(org.springframework.http.HttpMethod::name).sorted()
                        .collect(java.util.stream.Collectors.joining(", ")));
    }

    @ExceptionHandler(org.springframework.web.HttpMediaTypeNotSupportedException.class)
    public ProblemDetail handleMediaType(org.springframework.web.HttpMediaTypeNotSupportedException ex) {
        return problem(ErrorCode.UNSUPPORTED_MEDIA_TYPE, String.valueOf(ex.getContentType()));
    }

    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnexpected(Exception ex) {
        log.error("Unhandled error", ex);
        return problem(ErrorCode.INTERNAL_ERROR);
    }
}
