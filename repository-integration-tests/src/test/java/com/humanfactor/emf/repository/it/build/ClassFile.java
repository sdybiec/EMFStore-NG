package com.humanfactor.emf.repository.it.build;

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
 * <p>Deliberately partial. The parser walks the constant pool, the access flags, the supertypes and the field
 * table, and stops — it never touches methods or attributes, because nothing here asks about them. That is why it
 * is about eighty lines rather than a dependency on ASM.
 */
final class ClassFile {

    static final int ACC_INTERFACE = 0x0200;
    static final int ACC_SYNTHETIC = 0x1000;
    static final int ACC_ENUM = 0x4000;
    static final int ACC_MODULE = 0x8000;

    /** Internal name ({@code com/example/Foo}), as the constant pool spells it. */
    final String name;
    final String superName;
    final List<String> interfaces;
    final int accessFlags;
    final Set<String> fieldNames;

    private ClassFile(String name, String superName, List<String> interfaces, int accessFlags,
                      Set<String> fieldNames) {
        this.name = name;
        this.superName = superName;
        this.interfaces = interfaces;
        this.accessFlags = accessFlags;
        this.fieldNames = fieldNames;
    }

    boolean pinsSerialVersionUid() {
        return fieldNames.contains("serialVersionUID");
    }

    /** A record's identity is fixed by its components, so it is exempt; the marker is its superclass. */
    boolean isRecord() {
        return "java/lang/Record".equals(superName);
    }

    boolean isInterfaceEnumOrSynthetic() {
        return (accessFlags & (ACC_INTERFACE | ACC_ENUM | ACC_SYNTHETIC | ACC_MODULE)) != 0;
    }

    /** Reads {@code file}, or returns null when it is not a class file this parser understands. */
    static ClassFile read(Path file) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(Files.readAllBytes(file)); // big-endian, which is the class file's order
        if (b.remaining() < 10 || b.getInt() != 0xCAFEBABE) {
            return null;
        }
        b.getInt(); // minor and major version
        int poolCount = u2(b);
        String[] utf8 = new String[poolCount];
        int[] classNameIndex = new int[poolCount];
        for (int i = 1; i < poolCount; i++) {
            int tag = b.get() & 0xFF;
            switch (tag) {
                case 1 -> { // Utf8
                    byte[] bytes = new byte[u2(b)];
                    b.get(bytes);
                    utf8[i] = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
                }
                case 7, 8, 16, 19, 20 -> classNameIndex[i] = u2(b);       // Class / String / MethodType / …
                case 15 -> b.position(b.position() + 3);                  // MethodHandle
                case 3, 4, 9, 10, 11, 12, 17, 18 -> b.position(b.position() + 4);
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
        return new ClassFile(thisName, superName, interfaces, access, fields);
    }

    private static int u2(ByteBuffer b) {
        return b.getShort() & 0xFFFF;
    }
}
