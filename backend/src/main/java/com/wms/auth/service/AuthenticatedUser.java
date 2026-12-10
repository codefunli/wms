package com.wms.auth.service;

import java.util.Set;

/** Principal stored in the security context for the duration of one request. */
public record AuthenticatedUser(Long id, String username, Set<String> permissions) {
}
