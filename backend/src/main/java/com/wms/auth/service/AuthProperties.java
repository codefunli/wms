package com.wms.auth.service;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * wms.auth.* settings.
 *
 * @param jwtSecret      HMAC secret for access tokens, at least 32 bytes
 * @param accessTokenTtl lifetime of an access token
 * @param adminUsername  initial admin account created when the users table is empty
 * @param adminPassword  password for that account; must be changed after the first login
 */
@ConfigurationProperties(prefix = "wms.auth")
public record AuthProperties(String jwtSecret, Duration accessTokenTtl, String adminUsername, String adminPassword) {
}
