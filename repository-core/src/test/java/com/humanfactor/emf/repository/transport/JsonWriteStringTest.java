package com.humanfactor.emf.repository.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * {@code Json.writeString} copies runs that need no escape to the sink whole. This holds its output to the rule it
 * replaced, one character at a time, over every character below 0x80, the escapes at a string's start, middle and
 * end, a surrogate pair, a lone surrogate, and random strings drawn mostly from the characters that need escaping.
 *
 * <p>The reference below is the writer as it was before the change, kept here verbatim rather than re-derived, so a
 * change to the escaping rule itself fails this test as well as the run-copying.
 */
class JsonWriteStringTest {

    private static String reference(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20) {
                        String hex = Integer.toHexString(c);
                        sb.append("\\u");
                        for (int pad = hex.length(); pad < 4; pad++) {
                            sb.append('0');
                        }
                        sb.append(hex);
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }

    /** What a sink sees, recorded as the calls made, so a call that splits a run differently still compares equal. */
    private static String written(String s) {
        StringBuilder sb = new StringBuilder();
        Json.write(new Json.Sink() {
            @Override
            public void put(char c) {
                sb.append(c);
            }

            @Override
            public void put(String text) {
                sb.append(text);
            }
        }, s, false);
        return sb.toString();
    }

    @Test
    void everyStringWritesAsItDidOneCharacterAtATime() {
        List<String> cases = new ArrayList<>(List.of("", "plain", "\"", "\\", "a\"b", "\"a", "a\"", "\n\r\t\b\f",
                "\u0000x\u001f", "x\u0001", "😀", "a\uD83Db", "\uDE00", "é ✓ \u007f"));
        for (char c = 0; c < 0x80; c++) {
            cases.add(String.valueOf(c));
            cases.add("ab" + c + "cd");
        }
        char[] alphabet = "ab\"\\\n\t\u0000\u001fé😀 ".toCharArray();
        Random random = new Random(20261210L);
        for (int n = 0; n < 2_000; n++) {
            char[] chars = new char[random.nextInt(12)];
            for (int i = 0; i < chars.length; i++) {
                chars[i] = alphabet[random.nextInt(alphabet.length)];
            }
            cases.add(new String(chars));
        }
        for (String s : cases) {
            assertEquals(reference(s), written(s), () -> "for " + s.chars().boxed().toList());
            assertEquals(reference(s), Json.write(s), () -> "string path, for " + s.chars().boxed().toList());
        }
    }
}
