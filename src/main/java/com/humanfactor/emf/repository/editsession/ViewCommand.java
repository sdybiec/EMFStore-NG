package com.humanfactor.emf.repository.editsession;

import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One edit gesture sent by a Tier B browser view to its server-hosted session (spec §3.2, build-out step 3):
 * the <b>dispatch</b> half of the thin view protocol. A command carries no model — it names an element and a
 * change, and {@link #applyTo(ApiChangeRecorder)} routes it into the session's recorder, which mutates the
 * authoritative server-side model and records the operation. The view then re-renders that model (the view is a
 * view, never a second model). Each command is JSON-serializable ({@link #toJson()} / {@link #fromJson}) so the
 * concrete WebSocket/HTTP transport just moves bytes.
 */
public interface ViewCommand {

    /** Routes this gesture into the session's editing API. */
    void applyTo(ApiChangeRecorder recorder);

    /** This command as a JSON-able map (a {@code "type"} discriminator plus its fields). */
    Map<String, Object> toJson();

    /** Decodes a command from its JSON map. */
    static ViewCommand fromJson(Map<String, Object> json) {
        String type = String.valueOf(json.get("type"));
        return switch (type) {
            case "create" -> new Create(str(json, "elementId"), str(json, "eclass"));
            case "setAttribute" -> new SetAttribute(str(json, "elementId"), str(json, "feature"), json.get("value"));
            case "setReference" -> new SetReference(str(json, "elementId"), str(json, "feature"), str(json, "target"));
            case "addReference" -> new AddReference(str(json, "elementId"), str(json, "feature"),
                    intOf(json.get("index")), strings(json.get("targets")));
            case "removeReference" -> new RemoveReference(str(json, "elementId"), str(json, "feature"), str(json, "target"));
            case "moveReference" -> new MoveReference(str(json, "elementId"), str(json, "feature"),
                    str(json, "target"), intOf(json.get("index")));
            case "delete" -> new Delete(str(json, "elementId"));
            case "beginGroup" -> new BeginGroup();
            case "endGroup" -> new EndGroup();
            default -> throw new IllegalArgumentException("unknown view command: " + type);
        };
    }

    // ---- gestures --------------------------------------------------------------

    /** Create an element of {@code eclass} with the given id. */
    record Create(String elementId, String eclass) implements ViewCommand {
        @Override public void applyTo(ApiChangeRecorder r) {
            r.create(ModelElement.create(ModelElementId.fromString(elementId), eclass));
        }
        @Override public Map<String, Object> toJson() {
            return map("type", "create", "elementId", elementId, "eclass", eclass);
        }
    }

    /** Set (or clear, with a null value) a single attribute. */
    record SetAttribute(String elementId, String feature, Object value) implements ViewCommand {
        @Override public void applyTo(ApiChangeRecorder r) {
            r.setAttribute(ModelElementId.fromString(elementId), feature, value);
        }
        @Override public Map<String, Object> toJson() {
            return map("type", "setAttribute", "elementId", elementId, "feature", feature, "value", value);
        }
    }

    /** Set (or clear, with a null target) a single-valued reference. */
    record SetReference(String elementId, String feature, String target) implements ViewCommand {
        @Override public void applyTo(ApiChangeRecorder r) {
            r.setSingleReference(ModelElementId.fromString(elementId), feature,
                    target == null ? null : ModelElementId.fromString(target));
        }
        @Override public Map<String, Object> toJson() {
            return map("type", "setReference", "elementId", elementId, "feature", feature, "target", target);
        }
    }

    /** Insert targets into a multi-valued reference at an index. */
    record AddReference(String elementId, String feature, int index, List<String> targets) implements ViewCommand {
        @Override public void applyTo(ApiChangeRecorder r) {
            r.addToReference(ModelElementId.fromString(elementId), feature, index,
                    targets.stream().map(ModelElementId::fromString).toList());
        }
        @Override public Map<String, Object> toJson() {
            return map("type", "addReference", "elementId", elementId, "feature", feature,
                    "index", index, "targets", List.copyOf(targets));
        }
    }

    /** Remove a target from a multi-valued reference. */
    record RemoveReference(String elementId, String feature, String target) implements ViewCommand {
        @Override public void applyTo(ApiChangeRecorder r) {
            r.removeFromReference(ModelElementId.fromString(elementId), feature, ModelElementId.fromString(target));
        }
        @Override public Map<String, Object> toJson() {
            return map("type", "removeReference", "elementId", elementId, "feature", feature, "target", target);
        }
    }

    /** Move a target to a new index within a multi-valued reference. */
    record MoveReference(String elementId, String feature, String target, int index) implements ViewCommand {
        @Override public void applyTo(ApiChangeRecorder r) {
            r.moveReference(ModelElementId.fromString(elementId), feature, ModelElementId.fromString(target), index);
        }
        @Override public Map<String, Object> toJson() {
            return map("type", "moveReference", "elementId", elementId, "feature", feature,
                    "target", target, "index", index);
        }
    }

    /** Delete an element (and its contents). */
    record Delete(String elementId) implements ViewCommand {
        @Override public void applyTo(ApiChangeRecorder r) {
            r.delete(ModelElementId.fromString(elementId));
        }
        @Override public Map<String, Object> toJson() {
            return map("type", "delete", "elementId", elementId);
        }
    }

    /** Open a composite boundary — edits until {@link EndGroup} form one undoable/commit group. */
    record BeginGroup() implements ViewCommand {
        @Override public void applyTo(ApiChangeRecorder r) {
            r.beginComposite();
        }
        @Override public Map<String, Object> toJson() {
            return map("type", "beginGroup");
        }
    }

    /** Close the innermost composite boundary. */
    record EndGroup() implements ViewCommand {
        @Override public void applyTo(ApiChangeRecorder r) {
            r.endComposite();
        }
        @Override public Map<String, Object> toJson() {
            return map("type", "endGroup");
        }
    }

    // ---- helpers ---------------------------------------------------------------

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static String str(Map<String, Object> json, String key) {
        Object v = json.get(key);
        return v == null ? null : String.valueOf(v);
    }

    private static int intOf(Object value) {
        if (!(value instanceof Number n)) {
            throw new IllegalArgumentException("expected a number, got: " + value);
        }
        return n.intValue();
    }

    @SuppressWarnings("unchecked")
    private static List<String> strings(Object value) {
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException("expected a list, got: " + value);
        }
        return list.stream().map(String::valueOf).toList();
    }
}
