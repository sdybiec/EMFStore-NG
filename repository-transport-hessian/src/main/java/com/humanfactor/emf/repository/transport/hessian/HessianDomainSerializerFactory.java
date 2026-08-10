package com.humanfactor.emf.repository.transport.hessian;

import com.caucho.hessian.io.AbstractDeserializer;
import com.caucho.hessian.io.AbstractHessianInput;
import com.caucho.hessian.io.AbstractHessianOutput;
import com.caucho.hessian.io.AbstractSerializer;
import com.caucho.hessian.io.AbstractSerializerFactory;
import com.caucho.hessian.io.ClassFactory;
import com.caucho.hessian.io.Deserializer;
import com.caucho.hessian.io.MapDeserializer;
import com.caucho.hessian.io.Serializer;
import com.caucho.hessian.io.SerializerFactory;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The Hessian serializer/deserializer factory that lets the raw repository domain graph travel over
 * the RPC transport (RepositoryEndpoint arguments and results — {@code Version}, {@code ChangePackage},
 * {@code LogMessage}, {@code VersionId}, {@code LockToken}, the operation taxonomy). Hessian 4.0.66's
 * default serializers cannot handle three things the domain uses, and this factory supplies each:
 *
 * <ul>
 *   <li><b>Java records</b> ({@code VersionId}, {@code LogMessage}, {@code LockToken}) — the default
 *       {@code UnsafeSerializer} throws "can't get field offset on a record class". Handled by a
 *       generic serializer that writes each record component as a map and reconstructs it through the
 *       canonical constructor. Records are written <em>inline</em> (never as a Hessian reference), so
 *       the read/write reference tables stay aligned — otherwise a shared reference later in the
 *       stream resolves to the wrong object.</li>
 *   <li><b>{@link Instant}</b> — Hessian reflects into {@code java.time} and hits
 *       {@code InaccessibleObjectException} under the module system. Written as an
 *       {@code epochSecond}/{@code nano} map.</li>
 *   <li><b>JDK immutable collections</b> ({@code List.of}/{@code List.copyOf} inside
 *       {@code ChangePackage}/{@code Version}) — the default picks the reflective serializer and fails.
 *       Lists and maps are written by small <em>untyped</em> element-wise serializers (so the reader
 *       rebuilds an {@code ArrayList} / {@code LinkedHashMap} without a per-container
 *       {@code Class.newInstance()} probe — see {@link #COLLECTION_SERIALIZER} / {@link #MAP_SERIALIZER}).
 *       This also avoids the exception-per-container cost profiling found on the {@code getChanges}
 *       decode path.</li>
 * </ul>
 *
 * <p>{@link #serializerFactory()} bundles this with the type-allowlist guard (whitelist mode +
 * the repository package + {@code java.time}), so an untrusted stream can construct only those types.
 */
public final class HessianDomainSerializerFactory extends AbstractSerializerFactory {

    @Override
    @SuppressWarnings("rawtypes") // AbstractSerializerFactory declares getSerializer(Class); a parameterized override would not bind
    public Serializer getSerializer(Class cl) {
        if (cl == Instant.class) {
            return INSTANT_SERIALIZER;
        }
        if (cl.isRecord()) {
            return RECORD_SERIALIZER;
        }
        if (Map.class.isAssignableFrom(cl)) {
            return MAP_SERIALIZER; // untyped element-wise map; handles Map.of / Map.copyOf
        }
        if (Collection.class.isAssignableFrom(cl)) {
            return COLLECTION_SERIALIZER; // untyped element-wise list; handles List.of / List.copyOf
        }
        return null; // fall through to Hessian's default (Unsafe) for ordinary classes
    }

    @Override
    @SuppressWarnings("rawtypes") // AbstractSerializerFactory declares getDeserializer(Class); a parameterized override would not bind
    public Deserializer getDeserializer(Class cl) {
        if (cl == Instant.class) {
            return INSTANT_DESERIALIZER;
        }
        if (cl != null && cl.isRecord()) {
            return new RecordDeserializer(cl);
        }
        if (cl != null && Map.class.isAssignableFrom(cl)) {
            return MAP_DESERIALIZER; // rebuild an (insertion-ordered) LinkedHashMap, no newInstance probe
        }
        return null;
    }

    // A collection serializer that writes the list *without* its concrete type. Hessian's built-in
    // CollectionSerializer always emits the runtime class name for any java.util collection other than
    // ArrayList (setSendJavaType(false) does NOT suppress it — see CollectionSerializer.writeObject),
    // and the reader then calls Class.newInstance() on that class in CollectionDeserializer.createList().
    // For the domain's JDK immutable collections (List.of / List.copyOf) that has no no-arg constructor,
    // so the call throws — and fills in a stack trace — on every collection before falling back to
    // ArrayList. Profiling showed this exception path was ~55% of getChanges decode allocation. Emitting
    // an untyped list makes the reader build an ArrayList directly: no probe, no per-collection exception.
    // (List equality is content-based, so the concrete receive-side type is irrelevant.)
    private static final Serializer COLLECTION_SERIALIZER = new AbstractSerializer() {
        @Override
        public void writeObject(Object obj, AbstractHessianOutput out) throws IOException {
            if (out.addRef(obj)) {
                return; // already emitted earlier in the stream — write a back-reference (as Hessian does)
            }
            Collection<?> collection = (Collection<?>) obj;
            boolean hasEnd = out.writeListBegin(collection.size(), null); // null type ⇒ reader uses ArrayList
            for (Object element : collection) {
                out.writeObject(element);
            }
            if (hasEnd) {
                out.writeListEnd();
            }
        }
    };

    // The same treatment for maps. Hessian's MapSerializer also hard-codes the runtime type for any
    // java.util map (setSendJavaType(false) does not suppress it), so a Map.of / Map.copyOf would make
    // the reader Class.newInstance()-probe an immutable type in MapDeserializer.createMap() and throw —
    // exactly the collection failure. Writing the map untyped avoids the probe; the paired deserializer
    // rebuilds a LinkedHashMap so insertion order survives the round trip (an untyped map would otherwise
    // default to an unordered HashMap on read — lists keep their order for free, maps do not).
    private static final Serializer MAP_SERIALIZER = new AbstractSerializer() {
        @Override
        public void writeObject(Object obj, AbstractHessianOutput out) throws IOException {
            if (out.addRef(obj)) {
                return; // already emitted earlier in the stream — write a back-reference (as Hessian does)
            }
            Map<?, ?> map = (Map<?, ?>) obj;
            out.writeMapBegin(null); // null type ⇒ reader uses MAP_DESERIALIZER, no newInstance probe
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                out.writeObject(entry.getKey());
                out.writeObject(entry.getValue());
            }
            out.writeMapEnd();
        }
    };

    // Rebuild every map as a LinkedHashMap via Hessian's own MapDeserializer. Fixing the target type to
    // LinkedHashMap (which has a no-arg constructor) means createMap() never throws — no immutable-type
    // newInstance probe — while insertion order is preserved. Delegating to MapDeserializer (rather than a
    // hand-rolled readMap) also covers the object-instance form Hessian uses when the type-allowlist denies
    // a class and degrades it to a map, so a hostile untrusted object still decodes to a plain map.
    private static final Deserializer MAP_DESERIALIZER = new MapDeserializer(LinkedHashMap.class);

    /** A fully configured factory: the domain serializers plus the strict type-allowlist guard. */
    public static SerializerFactory serializerFactory() {
        SerializerFactory factory = new SerializerFactory();
        factory.addFactory(new HessianDomainSerializerFactory());
        ClassFactory classes = factory.getClassFactory();
        classes.setWhitelist(true); // deny every class not explicitly allowed below
        classes.allow("com.humanfactor.emf.repository.*");
        classes.allow("java.time.*");
        return factory;
    }

    // ---- records ---------------------------------------------------------------

    private static final Serializer RECORD_SERIALIZER = new AbstractSerializer() {
        @Override
        public void writeObject(Object obj, AbstractHessianOutput out) throws IOException {
            // No addRef: records are immutable value types, written inline so ref tables stay aligned.
            Class<?> type = obj.getClass();
            out.writeMapBegin(type.getName());
            try {
                for (RecordComponent component : type.getRecordComponents()) {
                    out.writeString(component.getName());
                    out.writeObject(component.getAccessor().invoke(obj));
                }
            } catch (ReflectiveOperationException e) {
                throw new IOException("cannot serialize record " + type, e);
            }
            out.writeMapEnd();
        }
    };

    private static final class RecordDeserializer extends AbstractDeserializer {
        private final Class<?> type;
        private final RecordComponent[] components;
        private final Constructor<?> canonical;

        RecordDeserializer(Class<?> type) {
            this.type = type;
            this.components = type.getRecordComponents();
            Class<?>[] parameterTypes = Arrays.stream(components)
                    .map(RecordComponent::getType).toArray(Class<?>[]::new);
            try {
                this.canonical = type.getDeclaredConstructor(parameterTypes);
                this.canonical.setAccessible(true);
            } catch (NoSuchMethodException e) {
                throw new IllegalStateException("no canonical constructor for record " + type, e);
            }
        }

        @Override
        public Class<?> getType() {
            return type;
        }

        @Override
        public Object readObject(AbstractHessianInput in) throws IOException {
            return readMap(in);
        }

        @Override
        public Object readMap(AbstractHessianInput in) throws IOException {
            Map<String, Object> fields = new HashMap<>();
            while (!in.isEnd()) {
                fields.put(in.readString(), in.readObject());
            }
            in.readMapEnd();
            Object[] args = new Object[components.length];
            for (int i = 0; i < components.length; i++) {
                args[i] = fields.get(components[i].getName());
            }
            try {
                return canonical.newInstance(args);
            } catch (ReflectiveOperationException e) {
                throw new IOException("cannot construct record " + type, e);
            }
        }
    }

    // ---- java.time.Instant -----------------------------------------------------

    private static final Serializer INSTANT_SERIALIZER = new AbstractSerializer() {
        @Override
        public void writeObject(Object obj, AbstractHessianOutput out) throws IOException {
            Instant instant = (Instant) obj;
            out.writeMapBegin("java.time.Instant");
            out.writeString("epochSecond");
            out.writeObject(instant.getEpochSecond());
            out.writeString("nano");
            out.writeObject(instant.getNano());
            out.writeMapEnd();
        }
    };

    private static final Deserializer INSTANT_DESERIALIZER = new AbstractDeserializer() {
        @Override
        public Class<?> getType() {
            return Instant.class;
        }

        @Override
        public Object readObject(AbstractHessianInput in) throws IOException {
            return readMap(in);
        }

        @Override
        public Object readMap(AbstractHessianInput in) throws IOException {
            long epochSecond = 0;
            int nano = 0;
            while (!in.isEnd()) {
                String field = in.readString();
                Object value = in.readObject();
                if ("epochSecond".equals(field)) {
                    epochSecond = ((Number) value).longValue();
                } else if ("nano".equals(field)) {
                    nano = ((Number) value).intValue();
                }
            }
            in.readMapEnd();
            return Instant.ofEpochSecond(epochSecond, nano);
        }
    };
}
