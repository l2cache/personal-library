package com.personallibrary.processing;

import java.util.regex.Pattern;

/** The identity of a pipeline stage: upper-case words joined by underscores, stored in {@code processing_job.stage}. */
public record StageKey(String value) {

    private static final Pattern FORMAT = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");

    public static final StageKey COVER = new StageKey("COVER");
    public static final StageKey EXTRACT_TEXT = new StageKey("EXTRACT_TEXT");
    public static final StageKey PAGE_LABELS = new StageKey("PAGE_LABELS");
    public static final StageKey TOC_LOCATE = new StageKey("TOC_LOCATE");
    public static final StageKey TOC_PARSE = new StageKey("TOC_PARSE");
    public static final StageKey SECTION_MAP = new StageKey("SECTION_MAP");
    public static final StageKey CHUNK = new StageKey("CHUNK");
    public static final StageKey EMBED = new StageKey("EMBED");

    public StageKey {
        if (!FORMAT.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid stage key '" + value + "'");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
