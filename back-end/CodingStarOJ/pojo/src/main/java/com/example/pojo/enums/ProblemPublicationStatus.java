package com.example.pojo.enums;

import java.util.Locale;

/**
 * Controls whether a problem is visible to ordinary users.
 *
 * <p>The existing {@code archived} flag is retained for the old archive
 * semantics.  Publication is deliberately modelled separately so an AI
 * generated problem can be fully materialized and reviewed without becoming
 * visible merely because it already has a reference solution.</p>
 */
public enum ProblemPublicationStatus {
    DRAFT,
    PUBLISHED;

    /**
     * Parses persisted state without ever making an unknown value public.
     *
     * <p>Historical rows are migrated to {@link #PUBLISHED} by schema.sql.
     * If that migration is missing or incomplete, null, blank and unknown
     * values remain hidden instead of failing open.</p>
     */
    public static ProblemPublicationStatus from(String value) {
        if (value == null || value.isBlank()) return DRAFT;
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return DRAFT;
        }
    }
}
