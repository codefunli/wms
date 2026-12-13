package com.wms.common.error;

import org.springframework.context.support.DefaultMessageSourceResolvable;

/** Business error carrying a stable code and the arguments for its localized detail message. */
public class ApiException extends RuntimeException {

    private final ErrorCode code;
    private final transient Object[] args;

    public ApiException(ErrorCode code, Object... args) {
        super(code.name());
        this.code = code;
        this.args = args;
    }

    public ErrorCode code() {
        return code;
    }

    public Object[] args() {
        return args;
    }

    public static ApiException notFound(String entity, Object id) {
        // The entity name is resolved as entity.<name> in the request language
        return new ApiException(ErrorCode.NOT_FOUND,
                new DefaultMessageSourceResolvable(new String[] {"entity." + entity}, entity), id);
    }

    /** For references by business code (SKU, warehouse code…) as external systems send them. */
    public static ApiException codeNotFound(String entity, String code) {
        return new ApiException(ErrorCode.CODE_NOT_FOUND,
                new DefaultMessageSourceResolvable(new String[] {"entity." + entity}, entity), code);
    }
}
