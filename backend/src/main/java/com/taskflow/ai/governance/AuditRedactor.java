package com.taskflow.ai.governance;

import java.util.regex.Pattern;

/**
 * Makes tool arguments fit for the audit trail (Phase 3.5): free-text descriptions are masked (they are user content,
 * not needed to reconstruct what happened) and the result is cut to the configured length.
 */
public final class AuditRedactor {

    private static final Pattern DESCRIPTION = Pattern.compile(
            "(\"description\"\\s*:\\s*)\"(?:[^\"\\\\]|\\\\.)*\"");

    private AuditRedactor() {
    }

    public static String redact(String text, int maxLength) {
        if (text == null) {
            return null;
        }
        String masked = DESCRIPTION.matcher(text).replaceAll("$1\"[redacted]\"");
        return masked.length() <= maxLength ? masked : masked.substring(0, maxLength - 1) + "…";
    }
}
