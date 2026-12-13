package com.wms.auth.service;

import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.system.service.SettingsService;
import java.math.BigDecimal;
import java.security.SecureRandom;
import org.springframework.stereotype.Component;

/**
 * Password rules (design doc 8.19): at least auth.passwordMinLength characters (default 8), at least one letter and one
 * digit, and not the user name. Temporary passwords given out by an administrator follow the same rules.
 */
@Component
public class PasswordPolicy {

    // No 0/O, 1/l/I: temporary passwords are read out or written down
    private static final String LETTERS = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final String DIGITS = "23456789";
    private final SecureRandom random = new SecureRandom();
    private final SettingsService settings;

    public PasswordPolicy(SettingsService settings) {
        this.settings = settings;
    }

    public int minLength() {
        return settings.number(SettingsService.AUTH_PASSWORD_MIN_LENGTH, null, BigDecimal.valueOf(8)).intValue();
    }

    public void check(String username, String password) {
        int min = minLength();
        if (password == null || password.length() < min || password.length() > 128
                || password.chars().noneMatch(Character::isLetter) || password.chars().noneMatch(Character::isDigit)
                || password.equalsIgnoreCase(username)) {
            throw new ApiException(ErrorCode.WEAK_PASSWORD, min);
        }
    }

    /** A random password of max(minLength, 10) characters with letters and at least two digits. */
    public String temporary() {
        int n = Math.max(minLength(), 10);
        char[] out = new char[n];
        for (int i = 0; i < n; i++) {
            String from = i % 4 == 3 ? DIGITS : LETTERS;
            out[i] = from.charAt(random.nextInt(from.length()));
        }
        return new String(out);
    }
}
