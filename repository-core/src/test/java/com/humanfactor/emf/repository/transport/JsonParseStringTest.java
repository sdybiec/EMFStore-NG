package com.humanfactor.emf.repository.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * {@code Json}'s string reader takes unescaped runs whole. This holds it to the reader it replaced, one character at a
 * time, kept verbatim below: over every character below 0x80 written and read back, escapes the writer never emits
 * (an escaped solidus, an upper-case hex escape), 2,000 random strings, and the two errors with their positions.
 */
class JsonParseStringTest {

    /** The reader before the change: a JSON string literal at the start of the text, one character at a time. */
    private static String reference(String s) {
        int pos = 0;
        if (s.charAt(pos) != '"') {
            throw new IllegalArgumentException("JSON: expected '\"' @" + pos);
        }
        pos++;
        StringBuilder sb = new StringBuilder();
        while (true) {
            if (pos >= s.length()) {
                throw new IllegalArgumentException("JSON: unterminated string @" + pos);
            }
            char c = s.charAt(pos++);
            if (c == '"') {
                return sb.toString();
            }
            if (c == '\\') {
                char e = s.charAt(pos++);
                switch (e) {
                    case '"' -> sb.append('"');
                    case '\\' -> sb.append('\\');
                    case '/' -> sb.append('/');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'u' -> {
                        sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                        pos += 4;
                    }
                    default -> throw new IllegalArgumentException("JSON: bad escape \\" + e + " @" + pos);
                }
            } else {
                sb.append(c);
            }
        }
    }

    @Test
    void everyStringReadsAsItDidOneCharacterAtATime() {
        List<String> literals = new ArrayList<>(List.of("\"\"", "\"plain\"", "\"a\\/b\"", "\"\\u00E9\\u00e9x\"",
                "\"\\\"\"", "\"x\\\\\"", "\"\\n\\r\\t\\b\\f\"", "\"tail after \\t escape\""));
        for (char c = 0; c < 0x80; c++) {
            literals.add(Json.write("ab" + c + "cd"));
            literals.add(Json.write(String.valueOf(c)));
        }
        char[] alphabet = "ab\"\\\n\t\u0000\u001fé😀 /".toCharArray();
        Random random = new Random(20261211L);
        for (int n = 0; n < 2_000; n++) {
            char[] chars = new char[random.nextInt(12)];
            for (int i = 0; i < chars.length; i++) {
                chars[i] = alphabet[random.nextInt(alphabet.length)];
            }
            literals.add(Json.write(new String(chars)));
        }
        for (String literal : literals) {
            assertEquals(reference(literal), Json.parse(literal), () -> "for " + literal);
        }
    }

    @Test
    void theErrorsAndTheirPositionsAreUnchanged() {
        for (String bad : List.of("\"unterminated", "\"bad \\q escape\"", "\"ends in a run")) {
            IllegalArgumentException expected = assertThrows(IllegalArgumentException.class, () -> reference(bad));
            IllegalArgumentException actual = assertThrows(IllegalArgumentException.class, () -> Json.parse(bad));
            assertEquals(expected.getMessage(), actual.getMessage(), () -> "for " + bad);
        }
    }
}
