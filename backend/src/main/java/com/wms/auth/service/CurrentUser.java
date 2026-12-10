package com.wms.auth.service;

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
}
