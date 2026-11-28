package com.personallibrary.organization;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.personallibrary.shared.TextFolding;

/**
 * When two labels mean the same tag for the purpose of <em>matching</em> a proposed label to the existing vocabulary.
 * It is richer than the identity of a tag ({@link Tag#normalize}, which only ignores case, accents and spacing):
 *
 * <ul>
 *   <li>a hyphen, underscore, slash or dash is a space: {@code domain-driven design} is {@code domain driven design};</li>
 *   <li>punctuation at the end is dropped: {@code design.} is {@code design};</li>
 *   <li>a short acronym in parentheses is a name of its own: {@code Domain driven design (DDD)} is both
 *       {@code domain driven design} and {@code ddd}.</li>
 * </ul>
 *
 * Symbols that carry meaning stay: {@code C}, {@code C++}, {@code C#} and {@code .NET} are distinct. The stored key of
 * a tag does not change (existing tags, collections that name them and the unique index stay valid); this form is
 * computed when two labels are compared and never stored. A label that matches by this rule is used as the existing
 * tag without asking a model.
 */
public final class TagMatch {

    private static final Pattern ACRONYM = Pattern.compile("^(.*\\S)\\s*\\(([\\p{L}\\p{N}]{2,8})\\)\\s*$");
    private static final Pattern DASHES = Pattern.compile("[\\-_/\\u2010-\\u2015]+");
    private static final Pattern TRAILING = Pattern.compile("[.,;:!?]+$");

    private TagMatch() {
    }

    /** The comparison forms of a label: one, or two for a label with an acronym in parentheses. */
    public static Set<String> keys(String label) {
        String display = TextFolding.display(label == null ? "" : label);
        Set<String> keys = new LinkedHashSet<>();
        Matcher m = ACRONYM.matcher(display);
        if (m.matches() && !m.group(1).isBlank()) {
            keys.add(simple(m.group(1)));
            keys.add(simple(m.group(2)));
        } else {
            keys.add(simple(display));
        }
        keys.remove("");
        return keys;
    }

    /** Whether the two labels are the same tag for matching. */
    public static boolean same(String a, String b) {
        Set<String> left = keys(a);
        for (String key : keys(b)) {
            if (left.contains(key)) {
                return true;
            }
        }
        return false;
    }

    private static String simple(String text) {
        String key = TextFolding.key(text).toLowerCase(Locale.ROOT);
        key = DASHES.matcher(key).replaceAll(" ");
        key = TRAILING.matcher(key.strip()).replaceAll("");
        return key.replaceAll("\\s+", " ").strip();
    }
}
