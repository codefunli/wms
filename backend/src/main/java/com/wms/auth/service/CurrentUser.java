package com.wms.auth.service;

import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/** Static access to the authenticated user of the current request. */
public final class CurrentUser {

    private CurrentUser() {
    }

    public static AuthenticatedUser getOrNull() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof AuthenticatedUser user ? user : null;
    }

    public static Long idOrNull() {
        AuthenticatedUser user = getOrNull();
        return user == null ? null : user.id();
    }

    public static AuthenticatedUser require() {
        AuthenticatedUser user = getOrNull();
        if (user == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED);
        }
        return user;
    }

    /** Fails with WAREHOUSE_FORBIDDEN unless the user is assigned to the warehouse (ADMIN always passes). */
    public static void requireWarehouse(Long warehouseId) {
        if (!require().canAccessWarehouse(warehouseId)) {
            throw new ApiException(ErrorCode.WAREHOUSE_FORBIDDEN, warehouseId);
        }
    }
}
