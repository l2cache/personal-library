package com.personallibrary.processing.internal;

import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * The random tag name that fences text copied from a book inside a prompt: it occurs nowhere in the text, so the text
 * cannot close the block it is placed in and pose as an instruction.
 */
final class Boundary {

    private static final SecureRandom RANDOM = new SecureRandom();

    private Boundary() {
    }

    static String of(String text) {
        while (true) {
            byte[] bytes = new byte[12];
            RANDOM.nextBytes(bytes);
            String candidate = "data-" + HexFormat.of().formatHex(bytes);
            if (text == null || !text.contains(candidate)) {
                return candidate;
            }
        }
    }
}
