package com.personallibrary.model;

import java.util.Locale;

/** Reasoning effort, from cheapest to most thorough. Sent only to models that support it. */
public enum Effort {
    LOW, MEDIUM, HIGH, XHIGH, MAX;

    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Effort fromKey(String key) {
        return valueOf(key.trim().toUpperCase(Locale.ROOT));
    }
}
