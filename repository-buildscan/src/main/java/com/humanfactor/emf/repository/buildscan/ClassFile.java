package com.humanfactor.emf.repository.buildscan;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * As much of a {@code .class} file as it takes to ask two questions: what does this class extend and implement,
 * and does it declare a {@code serialVersionUID}?
 *
 * <h2>Why read bytes rather than load the class</h2>
 * {@link SerialVersionUidPinnedTest} began by loading classes reflectively, which quietly made its coverage a
 * function of one module's test classpath: a module could only be scanned if this one depended on it, so samples, a
 * CLI and an SWT editor were excluded on the grounds that depending on them would drag SWT's platform natives onto
 * the classpath — a real cost, paid to answer a question that never needed the class loaded. Reading the file
 * removes the trade entirely. Every module's compiled output is just bytes on disk, so the scan reaches the RCP
 * bundles and the samples at no cost and with no dependency at all.
 *
 * <p>It used to stop at the field table. The note here read <i>"it never touches methods or attributes, because
 * nothing here asks about them"</i>, which was true until {@link DisplayThreadTransportCallsTest} asked a third
 * question — <b>which methods does this one call</b> — and that question needs the method table, the {@code Code}
 * attribute and the bootstrap table. So the parser now reads those too, and the honest version of the old
 * sentence is: it reads what three checks ask and no more. It still has no line of ASM in it, and the two
 * questions above are answered from exactly the bytes they were before.
 *
 * <h2>Why the call list is ordered</h2>
 * {@link Call}s come out in bytecode order, which matters for one caller and would otherwise look like an
 * implementation detail. A lambda handed to a background-work helper has to be told apart from a lambda handed to
 * anything else, and in bytecode the only thing linking the two is adjacency: the {@code invokedynamic} that
 * creates the lambda is the nearest one before the {@code invokestatic} that consumes it. Sorting or de-duplicating
 * this list destroys that.
 */
public final class ClassFile {

    /**
     * Named because {@link Method#isPublicStatic} needed it and the one caller that asked the same question
     * wrote {@code 0x0001} inline, beside a named {@code ACC_STATIC} — half the test spelled out and half a
     * magic number, in the same boolean.
     */
    public static final int ACC_PUBLIC = 0x0001;

    public static final int ACC_INTERFACE = 0x0200;
    public static final int ACC_STATIC = 0x0008;
    public static final int ACC_SYNTHETIC = 0x1000;
    public static final int ACC_ENUM = 0x4000;
    public static final int ACC_MODULE = 0x8000;

    /**
     * How a call reaches its target, which decides whether the hierarchy has to be consulted — plus
     * {@link #STORE}, which is not a call.
     *
     * <p>{@code STORE} marks a reference being put somewhere: a field, a static, a local, an array slot. It is in
     * this list because adjacency is read off it, and <b>without it adjacency is wrong</b>. A lambda assigned to a
     * field compiles to {@code invokedynamic} followed by {@code putfield} and nothing else — no consuming call
     * at all — so on a list of calls alone the next unrelated {@code new} in the same method looks adjacent to
     * it. That really happened: {@code CopyOnWriteArrayList.<init>} was reported as taking a callback it never
     * saw, because a listener field was assigned two statements earlier. A {@code STORE} between the two stops
     * the backward scan, which is the whole of the fix.
     */
    public enum Kind { STATIC, VIRTUAL, SPECIAL, INTERFACE, DYNAMIC, STORE }

    /**
     * One call instruction. For {@link Kind#DYNAMIC} the target is the bootstrap's <em>implementation</em> method
     * — the synthetic {@code lambda$…} body, or the method a {@code ::} reference names — rather than the
     * functional interface, which is what makes a lambda's work attributable to the method that created it. A
     * dynamic call whose bootstrap names no implementation method (string concatenation is the common one) has a
     * null owner.
     *
     * @param sam for {@link Kind#DYNAMIC} only, the functional-interface method this site implements, as
     *            {@code owner#name} — {@code …/HistoryTreeContentProvider$OperationSource#operationsOf} for a
     *            {@code this::operationsOf} assigned to one of those. Read from the {@code invokedynamic}'s own
     *            NameAndType: its name is the interface method's, and its descriptor <em>returns</em> the
     *            interface. It is the other end of the lambda — the implementation method says what the callback
     *            does, this says what invoking it looks like at a call site, and nothing could join the two
     *            without it. Null for every other kind, for a concatenation bootstrap, and for a site whose
     *            descriptor returns something other than an object type
     */
    public record Call(Kind kind, String owner, String name, String descriptor, String sam) {
    }

    /** One declared method, with its calls in bytecode order. Abstract and native methods have no calls. */
    public record Method(int access, String name, String descriptor, List<Call> calls) {

        public boolean isLambdaBody() {
            return name.startsWith("lambda$");
        }

        /** Whether this method is both {@code public} and {@code static} — the shape a utility's cut is made of. */
        public boolean isPublicStatic() {
            return (access & ACC_STATIC) != 0 && (access & ACC_PUBLIC) != 0;
        }
    }

    /** Internal name ({@code com/example/Foo}), as the constant pool spells it. */
    public final String name;
    public final String superName;
    public final List<String> interfaces;
    public final int accessFlags;
    public final Set<String> fieldNames;
    public final List<Method> methods;

    /**
     * Every class named by this class's {@code InnerClasses} attribute, in the pool's spelling.
     *
     * <p>Wider than "the classes nested in this one": the attribute also names a nested type this class merely
     * <em>refers to</em>, so reading {@code Foo} yields {@code java/util/Map$Entry} alongside {@code Foo$1}.
     * A caller that wants this class's own auxiliaries filters on {@code startsWith(name + "$")}.
     *
     * <p><b>Why this is here and {@link Method#calls} was not enough.</b> The auxiliary class files javac emits
     * beside an outer one — anonymous classes, local classes and records, the synthetic switch-map for a
     * {@code switch} over an enum — are not all <em>called</em>. A local record is instantiated, so it appears
     * as a call owner; the switch-map is only read from, through {@code getstatic}, so it does not. A scan
     * built on call owners therefore sees some of a class's auxiliaries and not others, which is the worst of
     * the three possible answers. This attribute is the complete one, and it is what the JVM itself is going by
     * when it reports {@code NoClassDefFoundError} for a missing {@code Outer$1}.
     */
    public final List<String> innerClasses;

    private ClassFile(String name, String superName, List<String> interfaces, int accessFlags,
                      Set<String> fieldNames, List<Method> methods, List<String> innerClasses) {
        this.name = name;
        this.superName = superName;
        this.interfaces = interfaces;
        this.accessFlags = accessFlags;
        this.fieldNames = fieldNames;
        this.methods = methods;
        this.innerClasses = innerClasses;
    }

    public boolean pinsSerialVersionUid() {
        return fieldNames.contains("serialVersionUID");
    }

    /** A record's identity is fixed by its components, so it is exempt; the marker is its superclass. */
    public boolean isRecord() {
        return "java/lang/Record".equals(superName);
    }

    public boolean isInterfaceEnumOrSynthetic() {
        return (accessFlags & (ACC_INTERFACE | ACC_ENUM | ACC_SYNTHETIC | ACC_MODULE)) != 0;
    }

    /** Reads {@code file}, or returns null when it is not a class file this parser understands. */
    public static ClassFile read(Path file) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(Files.readAllBytes(file)); // big-endian, which is the class file's order
        if (b.remaining() < 10 || b.getInt() != 0xCAFEBABE) {
            return null;
        }
        b.getInt(); // minor and major version
        int poolCount = u2(b);
        String[] utf8 = new String[poolCount];
        int[] classNameIndex = new int[poolCount];
        int[] handleReference = new int[poolCount];   // MethodHandle  -> the Methodref it points at
        int[][] refParts = new int[poolCount][];      // Method/InterfaceMethodref -> {classIndex, nameAndType}
        int[][] natParts = new int[poolCount][];      // NameAndType   -> {nameIndex, descriptorIndex}
        int[][] dynamicParts = new int[poolCount][];  // InvokeDynamic -> {bootstrapIndex, nameAndType}
        int[] tags = new int[poolCount];
        for (int i = 1; i < poolCount; i++) {
            int tag = b.get() & 0xFF;
            tags[i] = tag;
            switch (tag) {
                case 1 -> { // Utf8
                    byte[] bytes = new byte[u2(b)];
                    b.get(bytes);
                    utf8[i] = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
                }
                case 7, 8, 16, 19, 20 -> classNameIndex[i] = u2(b);       // Class / String / MethodType / …
                case 15 -> {                                              // MethodHandle: kind, then the ref
                    b.get();
                    handleReference[i] = u2(b);
                }
                case 10, 11 -> refParts[i] = new int[] {u2(b), u2(b)};     // Method / InterfaceMethodref
                case 12 -> natParts[i] = new int[] {u2(b), u2(b)};         // NameAndType
                case 17, 18 -> dynamicParts[i] = new int[] {u2(b), u2(b)}; // Dynamic / InvokeDynamic
                case 3, 4, 9 -> b.position(b.position() + 4);              // Integer / Float / Fieldref
                case 5, 6 -> {                                            // Long / Double take two pool slots
                    b.position(b.position() + 8);
                    i++;
                }
                default -> throw new IOException("unknown constant pool tag " + tag + " in " + file);
            }
        }

        int access = u2(b);
        String thisName = utf8[classNameIndex[u2(b)]];
        int superIndex = u2(b);
        String superName = superIndex == 0 ? null : utf8[classNameIndex[superIndex]];
        List<String> interfaces = new ArrayList<>();
        for (int i = 0, n = u2(b); i < n; i++) {
            interfaces.add(utf8[classNameIndex[u2(b)]]);
        }
        Set<String> fields = new LinkedHashSet<>();
        for (int i = 0, n = u2(b); i < n; i++) {
            u2(b);                       // field access flags
            fields.add(utf8[u2(b)]);     // name
            u2(b);                       // descriptor
            for (int a = 0, attrs = u2(b); a < attrs; a++) {
                u2(b);                       // attribute name
                // The length is read into a local first, deliberately. Written as
                // `b.position(b.position() + b.getInt())` the receiver is evaluated before the argument, so the
                // captured position is the one from *before* the length was consumed and every skip lands four
                // bytes short — which desynchronises the field table and then fails far away with a nonsense
                // offset. It cost a debugging round; the local is the fix and this note is the reason.
                int length = b.getInt();
                b.position(b.position() + length);
            }
        }

        // The method table, and then the class attributes — in that order on disk, which is awkward because
        // BootstrapMethods is a CLASS attribute and the Code attributes that reference it come first. So the
        // method bodies are kept as raw bytes here and decoded once the bootstrap table is in hand.
        int methodCount = u2(b);
        int[] methodAccess = new int[methodCount];
        String[] methodName = new String[methodCount];
        String[] methodDescriptor = new String[methodCount];
        byte[][] methodCode = new byte[methodCount][];
        for (int i = 0; i < methodCount; i++) {
            methodAccess[i] = u2(b);
            methodName[i] = utf8[u2(b)];
            methodDescriptor[i] = utf8[u2(b)];
            for (int a = 0, attrs = u2(b); a < attrs; a++) {
                String attribute = utf8[u2(b)];
                int length = b.getInt();
                int end = b.position() + length;
                if ("Code".equals(attribute)) {
                    b.position(b.position() + 4);          // max_stack, max_locals
                    byte[] code = new byte[b.getInt()];
                    b.get(code);
                    methodCode[i] = code;
                }
                b.position(end);
            }
        }

        int[] bootstrapImplementation = new int[0];        // bootstrap attr index -> MethodHandle pool index
        List<String> innerClasses = new ArrayList<>();
        for (int a = 0, attrs = u2(b); a < attrs; a++) {
            String attribute = utf8[u2(b)];
            int length = b.getInt();
            int end = b.position() + length;
            if ("InnerClasses".equals(attribute)) {
                for (int i = 0, count = u2(b); i < count; i++) {
                    int inner = u2(b);
                    u2(b);                                  // outer_class_info_index — 0 for a local/anonymous class
                    u2(b);                                  // inner_name_index — 0 for an anonymous class
                    u2(b);                                  // inner_class_access_flags
                    if (inner != 0) {
                        innerClasses.add(utf8[classNameIndex[inner]]);
                    }
                }
            }
            if ("BootstrapMethods".equals(attribute)) {
                int count = u2(b);
                bootstrapImplementation = new int[count];
                for (int i = 0; i < count; i++) {
                    u2(b);                                  // the bootstrap method handle itself (the metafactory)
                    int argumentCount = u2(b);
                    for (int arg = 0; arg < argumentCount; arg++) {
                        int argument = u2(b);
                        // The lambda metafactory's second static argument is the implementation method. Found by
                        // tag rather than by position: a concatenation bootstrap's first argument is a String
                        // constant, so "take argument 1" would read whatever sat beside it.
                        if (tags[argument] == 15 && bootstrapImplementation[i] == 0) {
                            bootstrapImplementation[i] = argument;
                        }
                    }
                }
            }
            b.position(end);
        }

        List<Method> methods = new ArrayList<>(methodCount);
        for (int i = 0; i < methodCount; i++) {
            List<Call> calls = methodCode[i] == null ? List.of()
                    : callsIn(methodCode[i], utf8, classNameIndex, refParts, natParts, dynamicParts,
                            handleReference, bootstrapImplementation, file);
            methods.add(new Method(methodAccess[i], methodName[i], methodDescriptor[i], calls));
        }
        return new ClassFile(thisName, superName, interfaces, access, fields, methods, innerClasses);
    }

    /**
     * Operand byte counts by opcode; {@code -1} for the three whose length is not fixed.
     *
     * <p>The table is here because the alternative is not having one. A scan that looks for invoke opcodes without
     * walking instruction by instruction reads operand bytes as opcodes, and an operand that happens to be
     * {@code 0xB6} invents a call to whatever the next two bytes index — a false edge, in a graph whose whole
     * output is which methods reach the wire.
     */
    private static final int[] OPERANDS = operandTable();

    private static int[] operandTable() {
        int[] n = new int[256];
        for (int op = 0x10; op <= 0x14; op++) {
            n[op] = op == 0x10 || op == 0x12 ? 1 : 2;      // bipush/ldc take one, sipush/ldc_w/ldc2_w take two
        }
        for (int op = 0x15; op <= 0x19; op++) {
            n[op] = 1;                                      // iload … aload
        }
        for (int op = 0x36; op <= 0x3a; op++) {
            n[op] = 1;                                      // istore … astore
        }
        n[0x84] = 2;                                        // iinc
        for (int op = 0x99; op <= 0xa8; op++) {
            n[op] = 2;                                      // ifeq … jsr
        }
        n[0xa9] = 1;                                        // ret
        n[0xaa] = -1;                                       // tableswitch
        n[0xab] = -1;                                       // lookupswitch
        for (int op = 0xb2; op <= 0xb8; op++) {
            n[op] = 2;                                      // getstatic … invokestatic
        }
        n[0xb9] = 4;                                        // invokeinterface
        n[0xba] = 4;                                        // invokedynamic
        n[0xbb] = 2;                                        // new
        n[0xbc] = 1;                                        // newarray
        n[0xbd] = 2;                                        // anewarray
        n[0xc0] = 2;                                        // checkcast
        n[0xc1] = 2;                                        // instanceof
        n[0xc4] = -1;                                       // wide
        n[0xc5] = 3;                                        // multianewarray
        n[0xc6] = 2;                                        // ifnull
        n[0xc7] = 2;                                        // ifnonnull
        n[0xc8] = 4;                                        // goto_w
        n[0xc9] = 4;                                        // jsr_w
        return n;
    }

    private static List<Call> callsIn(byte[] code, String[] utf8, int[] classNameIndex, int[][] refParts,
                                      int[][] natParts, int[][] dynamicParts, int[] handleReference,
                                      int[] bootstrapImplementation, Path file) throws IOException {
        List<Call> calls = new ArrayList<>();
        int i = 0;
        while (i < code.length) {
            int op = code[i] & 0xFF;
            switch (op) {
                case 0xb6, 0xb7, 0xb8, 0xb9 -> {
                    Kind kind = switch (op) {
                        case 0xb6 -> Kind.VIRTUAL;
                        case 0xb7 -> Kind.SPECIAL;
                        case 0xb8 -> Kind.STATIC;
                        default -> Kind.INTERFACE;
                    };
                    calls.add(reference(kind, u2(code, i + 1), utf8, classNameIndex, refParts, natParts,
                            handleReference));
                    i += 1 + OPERANDS[op];
                }
                case 0xba -> {
                    int[] dynamic = dynamicParts[u2(code, i + 1)];
                    int bootstrap = dynamic == null ? -1 : dynamic[0];
                    int handle = bootstrap >= 0 && bootstrap < bootstrapImplementation.length
                            ? bootstrapImplementation[bootstrap] : 0;
                    String sam = dynamic == null ? null : sam(natParts[dynamic[1]], utf8);
                    Call implementation = handle == 0 ? new Call(Kind.DYNAMIC, null, null, null, null)
                            : reference(Kind.DYNAMIC, handle, utf8, classNameIndex, refParts, natParts,
                                    handleReference);
                    calls.add(new Call(Kind.DYNAMIC, implementation.owner(), implementation.name(),
                            implementation.descriptor(), sam));
                    i += 5;
                }
                case 0xaa -> {                                // tableswitch: pad to 4, then default/low/high
                    int pad = i + 1 + ((4 - ((i + 1) % 4)) % 4);
                    int low = (int) u4(code, pad + 4);
                    int high = (int) u4(code, pad + 8);
                    i = pad + 12 + 4 * (high - low + 1);
                }
                case 0xab -> {                                // lookupswitch: pad to 4, then default/npairs
                    int pad = i + 1 + ((4 - ((i + 1) % 4)) % 4);
                    i = pad + 8 + 8 * (int) u4(code, pad + 4);
                }
                case 0xb3, 0xb5, 0x3a, 0x4b, 0x4c, 0x4d, 0x4e, 0x53 -> {
                    // putstatic, putfield, astore, astore_0..3, aastore: a reference going somewhere. Recorded
                    // only so adjacency can tell "handed to the next call" from "assigned and left there".
                    calls.add(new Call(Kind.STORE, null, null, null, null));
                    i += 1 + OPERANDS[op];
                }
                case 0xc4 -> i += (code[i + 1] & 0xFF) == 0x84 ? 6 : 4;   // wide, wide iinc being the long one
                default -> {
                    int operands = OPERANDS[op];
                    if (operands < 0) {
                        throw new IOException("opcode " + Integer.toHexString(op) + " of unknown length in " + file);
                    }
                    i += 1 + operands;
                }
            }
        }
        return calls;
    }

    private static Call reference(Kind kind, int index, String[] utf8, int[] classNameIndex, int[][] refParts,
                                  int[][] natParts, int[] handleReference) {
        int ref = handleReference[index] != 0 ? handleReference[index] : index;
        int[] parts = refParts[ref];
        if (parts == null) {
            return new Call(kind, null, null, null, null);
        }
        int[] nat = natParts[parts[1]];
        return new Call(kind, utf8[classNameIndex[parts[0]]], utf8[nat[0]], utf8[nat[1]], null);
    }

    /**
     * {@code owner#name} of the functional-interface method an {@code invokedynamic} site implements.
     *
     * <p>The site's NameAndType carries both halves: the <b>name</b> is the interface method's own name (a
     * {@code Supplier} site is called {@code get}, an {@code OperationSource} site {@code operationsOf}), and the
     * <b>descriptor</b> takes the captured values and returns the interface. So the return type is the interface
     * — not a parameter, which is what it would be if the lambda were being passed rather than created.
     */
    private static String sam(int[] nameAndType, String[] utf8) {
        if (nameAndType == null) {
            return null;
        }
        String descriptor = utf8[nameAndType[1]];
        int returns = descriptor.lastIndexOf(')');
        if (returns < 0 || returns + 1 >= descriptor.length() || descriptor.charAt(returns + 1) != 'L') {
            return null;
        }
        return descriptor.substring(returns + 2, descriptor.length() - 1) + "#" + utf8[nameAndType[0]];
    }

    private static int u2(byte[] b, int at) {
        return ((b[at] & 0xFF) << 8) | (b[at + 1] & 0xFF);
    }

    private static long u4(byte[] b, int at) {
        return ((long) u2(b, at) << 16) | u2(b, at + 2);
    }

    private static int u2(ByteBuffer b) {
        return b.getShort() & 0xFFFF;
    }
}
