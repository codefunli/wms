package com.wms.common.web;

import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import java.util.Objects;

/** Optimistic locking for document actions: the client echoes the version it last saw (design doc 7.1). */
public final class Versions {

    private Versions() {
    }

    /** No-op when the client sent no version; otherwise it must match the current one. */
    public static void check(Long sent, Long current) {
        if (sent != null && !Objects.equals(sent, current)) {
            throw new ApiException(ErrorCode.VERSION_CONFLICT);
        }
    }
}
