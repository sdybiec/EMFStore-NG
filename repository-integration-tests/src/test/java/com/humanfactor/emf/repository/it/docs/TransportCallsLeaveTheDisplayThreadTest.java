package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * No workbench code calls a blocking transport method anywhere but inside a {@code BackgroundWork} lambda.
 *
 * <h2>The defect this exists for</h2>
 * An Eclipse handler's {@code execute(...)} runs on the SWT display thread, so a server round trip made from one
 * does not draw a slow progress bar — it <b>freezes the workbench</b>, and the window manager paints the
 * not-responding ghost over it. {@code BackgroundWork} exists to move those calls off that thread, and three
 * handlers were moved onto it when it was written. Nothing then checked that the next one would be.
 *
 * <p>It was not hypothetical. Opening an attachment nobody on that client had read yet went straight through
 * {@code BlobService.open} to the transport from the display thread for as long as the feature existed; it was
 * found by reading the handler, not by any check. Writing this guard then found <b>six more</b> — a checkout, two
 * branch listings and three logouts — none of which anything had noticed either.
 *
 * <h2>Why this is derived, and from what</h2>
 * The tempting shape is a list of blocking method names, and a list is what a guard like this must not have: the
 * next transport method added to the client would be absent from it, which is the same silence this check exists
 * to end. So nothing here is named except the two subjects — the transport client and the wrapping utility — and
 * three things are read out of the tree:
 *
 * <ol>
 *   <li><b>Which methods block.</b> There is exactly one place in the client where a thread waits for a server:
 *       the JDK's blocking {@code HttpClient.send}. A method of the client is blocking iff its body reaches that
 *       call, which is a reachability closure over one file — the client's own private request helpers sit between
 *       the public methods and the send, so the closure is what connects them. It yields a set in the dozens
 *       without a line of it being written down.</li>
 *   <li><b>How the workbench names the client.</b> The accessor is the record component of
 *       {@code RepositorySession} whose declared type is the client, read out of the record header rather than
 *       spelled here — renaming the component moves this check with it.</li>
 *   <li><b>Which sources are in scope.</b> The plugin that owns {@code BackgroundWork}. A new handler in that
 *       plugin is covered by existing; the test plugin beside it is not, because a test calling the transport
 *       directly on its own thread is doing nothing wrong.</li>
 * </ol>
 *
 * <h2>What it cannot see, which is the larger half</h2>
 * <b>Only calls made <em>on</em> the client are visible.</b> A workbench call that hands {@code session.client()}
 * to something else, or that goes through a kit seam holding a client of its own, reaches the same send and is
 * invisible here — {@code ShareActions.shareLocal} and {@code BlobService.open} are both of that shape, and the
 * second is the freeze that prompted all of this. Catching those means deciding whether a <em>kit</em> method
 * blocks, which is a reachability analysis across two more modules against receivers this scan cannot type. That
 * is worth building and is not approximated here: a guard that guesses at its own subject is worse than one whose
 * boundary is written down.
 *
 * <p>Two narrower blind spots, for the same reason. The region test asks whether a call sits inside a
 * {@code BackgroundWork} argument list, so a call moved off the display thread by some <em>other</em> means would
 * be reported — and a call put on {@code Display.asyncExec}, which is back on the display thread, would not be.
 * And it says nothing about whether the work in a lambda is {@code BackgroundWork}-eligible at all; that rule —
 * no project-model mutation — is the one its own note states and no check enforces.
 */
@Tag("docs")
class TransportCallsLeaveTheDisplayThreadTest {

    /** The transport client: the one type in this repository whose methods are server round trips. */
    private static final Path CLIENT = Path.of("repository-client", "src", "main", "java", "com", "humanfactor",
            "emf", "repository", "transport", "http", "client", "RepositoryHttpClient.java");

    /** The workbench record that hands the client out; the accessor name is read from its header. */
    private static final Path SESSION = Path.of("repository-rcp", "com.vellum.workbench.ui", "src", "com", "vellum",
            "workbench", "ui", "session", "RepositorySession.java");

    /** The simple name of the utility that moves work off the display thread, and of the type it hands out. */
    private static final String UTILITY = "BackgroundWork";
    private static final String CLIENT_TYPE = "RepositoryHttpClient";

    /**
     * The one call in this repository on which a thread waits for a server, and the seed of the closure below.
     *
     * <p>{@code java.net.http.HttpClient} is the only HTTP client the transport uses and this is its blocking
     * form; the asynchronous {@code sendAsync} is not used, and if it ever is, the method holding it will not be
     * in this set and the guard will stop demanding a wrapper for it — which is correct.
     */
    private static final String BLOCKING_CALL = "http.send(";

    /**
     * A floor on the derived set, so a closure that silently collapses is a failure rather than a pass.
     *
     * <p>Deliberately far below what it actually yields. The number this guards against is zero — a renamed field
     * or a reshaped request path emptying the seed, after which every assertion below is vacuously true — and a
     * floor set near the real figure is a hand-maintained count, which this branch has had drift four times.
     */
    private static final int FEWEST_PLAUSIBLE_BLOCKING_METHODS = 20;

    /** Likewise: the scan must find the call sites it is about before it may report that all of them are fine. */
    private static final int FEWEST_PLAUSIBLE_CALL_SITES = 5;

    @Test
    void everyWorkbenchCallOnTheTransportClientIsMadeOffTheDisplayThread() throws IOException {
        Set<String> blocking = blockingMethodNames();
        String accessor = clientAccessorName();
        Path scope = workbenchPluginSources();

        Pattern onTheClient = Pattern.compile(
                "\\." + Pattern.quote(accessor) + "\\(\\)\\s*\\.\\s*(\\w+)\\s*\\(");
        List<String> unwrapped = new ArrayList<>();
        int sites = 0;
        try (Stream<Path> tree = Files.walk(scope)) {
            for (Path file : tree.filter(p -> p.getFileName().toString().endsWith(".java")).toList()) {
                String code = codeOnly(read(file));
                List<int[]> wrappers = argumentRegionsOf(UTILITY, code);
                Matcher call = onTheClient.matcher(code);
                while (call.find()) {
                    if (!blocking.contains(call.group(1))) {
                        continue; // a local accessor — baseUri() and its relatives never reach the wire
                    }
                    sites++;
                    boolean wrapped = wrappers.stream().anyMatch(r -> r[0] <= call.start() && call.start() < r[1]);
                    if (!wrapped) {
                        unwrapped.add(scope.relativize(file) + ":" + lineOf(code, call.start())
                                + " — " + accessor + "()." + call.group(1) + "(...)");
                    }
                }
            }
        }

        assertTrue(sites >= FEWEST_PLAUSIBLE_CALL_SITES,
                "found only " + sites + " workbench calls on the transport client, which is too few to believe. "
                        + "Either the accessor is no longer called '" + accessor + "()' or the walk of " + scope
                        + " found nothing — and a scan that matches nothing reports every call site as fine.");
        assertEquals(List.of(), unwrapped,
                "these workbench calls reach a blocking transport method from outside a " + UTILITY + " lambda. "
                        + "An Eclipse handler runs on the SWT display thread, so each one freezes the workbench for "
                        + "the length of a server round trip rather than drawing a progress bar — the defect "
                        + UTILITY + " was written for. Wrap the call; if the surrounding code also mutates the "
                        + "project model, wrap only the round trip and leave the mutation on this thread, as "
                        + "Checkouts.checkout does.");
    }

    /**
     * The derivation's own preconditions: the closure has a seed, it grows past that seed, and it does not swallow
     * the whole class.
     *
     * <p>Three ways the check above could pass while meaning nothing, and each is a different failure. An empty
     * seed makes the blocking set empty and every call site local. A set that never grew past the seed means the
     * closure stopped connecting public methods to the private request helpers, which is most of what it is for.
     * And a set containing the plain accessors means it swallowed the class, after which the guard demands a
     * background thread for reading a field — the shape that would get it deleted rather than fixed.
     */
    @Test
    void theBlockingSetIsSeededByOneCallAndIsNeitherEmptyNorTheWholeClass() throws IOException {
        String code = codeOnly(read(repoRoot().resolve(CLIENT)));
        Map<String, List<String>> methods = methodBodiesByName(code);
        assertTrue(methods.size() > 50,
                "parsed only " + methods.size() + " methods out of " + CLIENT.getFileName() + "; the declaration "
                        + "scan has stopped recognising this file's shape, and everything derived from it is now "
                        + "about a class this test cannot read.");

        Set<String> seed = new TreeSet<>();
        methods.forEach((name, bodies) -> {
            if (bodies.stream().anyMatch(b -> b.contains(BLOCKING_CALL))) {
                seed.add(name);
            }
        });
        assertFalse(seed.isEmpty(),
                "no method of " + CLIENT.getFileName() + " contains '" + BLOCKING_CALL + "', so the blocking set "
                        + "is empty and the guard above passes without asking anything. Either the transport no "
                        + "longer waits on the JDK client under that field name, or the field was renamed — in "
                        + "which case rename it here too.");

        Set<String> blocking = blockingMethodNames();
        assertTrue(blocking.size() >= FEWEST_PLAUSIBLE_BLOCKING_METHODS,
                "the blocking closure yielded " + blocking.size() + " methods, under the floor of "
                        + FEWEST_PLAUSIBLE_BLOCKING_METHODS + ". It is seeded by " + seed + " and grows by "
                        + "unqualified self-calls; that it barely grew means the walk from the public methods "
                        + "down to the request helpers is broken, and most of the transport now reads as local.");

        for (String local : List.of("baseUri", "sessionId", "httpVersion", "useSession")) {
            assertFalse(blocking.contains(local),
                    local + "() reads a field and reaches no server, but the closure classified it as blocking. "
                            + "The self-call match has started crossing receivers — an unqualified name matched a "
                            + "call on some other object — and the guard above will now demand a background "
                            + "thread for reading a field.");
        }
    }

    /**
     * The accessor name is read out of the record, not written down here.
     *
     * <p>This is the needle the scan above searches for, and the only reason it is worth a test of its own: a
     * renamed component silently stops matching, and a scan that stops matching reports a clean tree. The floor in
     * the first test would catch that too — this one says <em>why</em> rather than that the count fell.
     */
    @Test
    void theWorkbenchNamesTheTransportClientWhereThisTestLooksForIt() throws IOException {
        String accessor = clientAccessorName();
        assertFalse(accessor.isBlank(),
                "no component of " + SESSION.getFileName() + " is declared as a " + CLIENT_TYPE + ", so there is "
                        + "no accessor to search the workbench for. If the session now reaches the transport some "
                        + "other way, this guard's needle has to move with it.");
        assertTrue(Files.isDirectory(workbenchPluginSources()),
                "cannot find the sources of the plugin that owns " + UTILITY + ", so the scan has nothing to walk.");
    }

    // ---------------------------------------------------------------------------------------------------------
    // the derivations
    // ---------------------------------------------------------------------------------------------------------

    /**
     * Every method of the transport client whose body reaches {@link #BLOCKING_CALL}.
     *
     * <p>Collapsed by name, so an overload set is blocking when any of its members is. That is the conservative
     * direction for a guard that demands a wrapper, and it is also the honest one: this scan cannot resolve
     * overloads, so it must not pretend to pick between them.
     */
    private static Set<String> blockingMethodNames() throws IOException {
        Map<String, List<String>> methods = methodBodiesByName(codeOnly(read(repoRoot().resolve(CLIENT))));

        // What each method calls on no receiver at all — its own class's methods, give or take a constructor and
        // the keywords that are also followed by a paren. Precomputed, so the closure below is set arithmetic.
        Pattern unqualified = Pattern.compile("(?<![.\\w])(\\w+)\\s*\\(");
        Map<String, Set<String>> calls = new HashMap<>();
        methods.forEach((name, bodies) -> {
            Set<String> called = new HashSet<>();
            for (String body : bodies) {
                Matcher m = unqualified.matcher(body);
                while (m.find()) {
                    called.add(m.group(1));
                }
            }
            calls.put(name, called);
        });

        Set<String> blocking = new TreeSet<>();
        methods.forEach((name, bodies) -> {
            if (bodies.stream().anyMatch(b -> b.contains(BLOCKING_CALL))) {
                blocking.add(name);
            }
        });
        boolean grew = true;
        while (grew) {
            grew = false;
            for (String name : methods.keySet()) {
                if (!blocking.contains(name) && !Collections.disjoint(calls.get(name), blocking)) {
                    blocking.add(name);
                    grew = true;
                }
            }
        }
        return blocking;
    }

    /** The name of {@link #SESSION}'s record component whose declared type is the transport client. */
    private static String clientAccessorName() throws IOException {
        String code = codeOnly(read(repoRoot().resolve(SESSION)));
        Matcher header = Pattern.compile("record\\s+\\w+\\s*\\(").matcher(code);
        if (!header.find()) {
            return "";
        }
        int open = header.end() - 1;
        int close = matchingParen(code, open);
        for (String component : code.substring(open + 1, close).split(",")) {
            String[] words = component.trim().split("\\s+");
            if (words.length == 2 && words[0].equals(CLIENT_TYPE)) {
                return words[1];
            }
        }
        return "";
    }

    /**
     * The {@code src} directory of the plugin that hands out the transport client — which is where its callers
     * are, and therefore what this scan must walk.
     *
     * <h2>This used to be derived from where {@link #UTILITY} lives, and that was a coincidence</h2>
     * The old version walked {@code repository-rcp} for {@code BackgroundWork.java} and took its {@code src}
     * directory. That worked for as long as the utility and the callers were in the same bundle, which they were
     * until ADR 0020 tier 1 moved {@code BackgroundWork} into {@code com.vellum.rcp.ui} so a third-party RCP host
     * could adopt it. The scan then walked a bundle holding three classes and no transport calls at all, and
     * {@link #FEWEST_PLAUSIBLE_CALL_SITES} caught it — a scan that matches nothing reports every call site as
     * fine, which is the one failure this file is built to avoid.
     *
     * <p>So the scope is now derived from {@link #SESSION}, which already names the bundle whose record hands the
     * client out. {@code UTILITY} is still what the scan looks for around each call, and it no longer matters
     * which bundle declares it — that is the right coupling, because the wrapper is allowed to move and the
     * callers are the subject.
     */
    private static Path workbenchPluginSources() {
        for (Path dir = repoRoot().resolve(SESSION).getParent(); dir != null; dir = dir.getParent()) {
            if (dir.getFileName().toString().equals("src")) {
                return dir;
            }
        }
        return repoRoot().resolve("repository-rcp").resolve("no-such-plugin");
    }

    // ---------------------------------------------------------------------------------------------------------
    // the reading
    // ---------------------------------------------------------------------------------------------------------

    /**
     * Method bodies of the outermost class, by name, braces included.
     *
     * <p>Walks the file tracking brace depth and tries a declaration match only at class-body depth, which is what
     * keeps a {@code for (...) {} } inside a method from being read as one. Nested types below that depth are
     * folded into the enclosing method's body, which over-approximates in the safe direction: a lambda or
     * anonymous class that reaches the wire makes its enclosing method blocking, and it does.
     */
    private static Map<String, List<String>> methodBodiesByName(String code) {
        Pattern declaration = Pattern.compile(
                "(?:(?:public|private|protected|static|final|synchronized|abstract|default|native|strictfp"
                        + "|<[^>]*>)\\s+)+[\\w.<>,\\[\\]?\\s]*?(\\w+)\\s*\\([^;{]*\\)\\s*(?:throws [\\w.,\\s]+)?\\{");
        Map<String, List<String>> bodies = new HashMap<>();
        Matcher match = declaration.matcher(code);
        int depth = 0;
        int i = 0;
        while (i < code.length()) {
            char c = code.charAt(i);
            if (c == '{') {
                depth++;
                i++;
            } else if (c == '}') {
                depth--;
                i++;
            } else {
                if (depth == 1 && match.region(i, code.length()).lookingAt()) {
                    int open = match.end() - 1;
                    int close = matchingBrace(code, open);
                    bodies.computeIfAbsent(match.group(1), k -> new ArrayList<>())
                            .add(code.substring(open, Math.min(close + 1, code.length())));
                    i = close + 1;
                } else {
                    i++;
                }
            }
        }
        return bodies;
    }

    /** The argument list of every {@code Utility.something(} invocation, as half-open offset ranges. */
    private static List<int[]> argumentRegionsOf(String utility, String code) {
        List<int[]> regions = new ArrayList<>();
        Matcher call = Pattern.compile(Pattern.quote(utility) + "\\s*\\.\\s*\\w+\\s*\\(").matcher(code);
        while (call.find()) {
            int open = call.end() - 1;
            regions.add(new int[] {open, matchingParen(code, open)});
        }
        return regions;
    }

    /**
     * {@code code} with every comment and string literal blanked to spaces, same length throughout.
     *
     * <p>Both halves matter and for different reasons. Comments, because this file's subjects are heavily
     * documented and {@code {@link #send}} is not a call — the note {@code InvocationInventoryTest} already
     * carries, that a scanner's needle must not match the prose about the needle. Literals, because a path or a
     * message is not code either. Same length, so an offset into the result still names a line of the original.
     */
    private static String codeOnly(String source) {
        char[] out = source.toCharArray();
        int n = source.length();
        int i = 0;
        while (i < n) {
            char c = source.charAt(i);
            if (c == '/' && i + 1 < n && source.charAt(i + 1) == '/') {
                while (i < n && source.charAt(i) != '\n') {
                    out[i++] = ' ';
                }
            } else if (c == '/' && i + 1 < n && source.charAt(i + 1) == '*') {
                out[i++] = ' ';
                while (i < n && !(source.charAt(i) == '*' && i + 1 < n && source.charAt(i + 1) == '/')) {
                    if (source.charAt(i) != '\n') {
                        out[i] = ' ';
                    }
                    i++;
                }
                for (int k = 0; k < 2 && i < n; k++) {
                    out[i++] = ' ';
                }
            } else if (c == '"' || c == '\'') {
                boolean block = c == '"' && i + 2 < n && source.charAt(i + 1) == '"' && source.charAt(i + 2) == '"';
                String fence = block ? "\"\"\"" : String.valueOf(c);
                for (int k = 0; k < fence.length() && i < n; k++) {
                    out[i++] = ' ';
                }
                while (i < n && !source.startsWith(fence, i)) {
                    if (source.charAt(i) == '\\' && i + 1 < n) {
                        out[i++] = ' ';
                    }
                    if (i < n) {
                        if (source.charAt(i) != '\n') {
                            out[i] = ' ';
                        }
                        i++;
                    }
                }
                for (int k = 0; k < fence.length() && i < n; k++) {
                    out[i++] = ' ';
                }
            } else {
                i++;
            }
        }
        return new String(out);
    }

    private static int matchingBrace(String code, int open) {
        return matching(code, open, '{', '}');
    }

    private static int matchingParen(String code, int open) {
        return matching(code, open, '(', ')');
    }

    private static int matching(String code, int open, char opener, char closer) {
        int depth = 0;
        for (int i = open; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == opener) {
                depth++;
            } else if (c == closer && --depth == 0) {
                return i;
            }
        }
        return code.length() - 1;
    }

    private static int lineOf(String code, int offset) {
        return (int) code.substring(0, offset).chars().filter(c -> c == '\n').count() + 1;
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException unreadable) {
            throw new UncheckedIOException("cannot read " + file, unreadable);
        }
    }

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("docs/design/README.md"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("cannot locate the repository root from " + Path.of("").toAbsolutePath());
        }
        return dir;
    }
}
