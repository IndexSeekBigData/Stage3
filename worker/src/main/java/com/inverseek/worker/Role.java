package com.inverseek.worker;

import java.util.Locale;

public enum Role {
    INGESTION, INDEXING, SEARCH;
    public String label() { return name().toLowerCase(Locale.ROOT); }
    public static Role parse(String value) { return valueOf(value.strip().toUpperCase(Locale.ROOT)); }
}
