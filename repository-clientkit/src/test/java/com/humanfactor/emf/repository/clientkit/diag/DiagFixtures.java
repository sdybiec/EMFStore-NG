package com.humanfactor.emf.repository.clientkit.diag;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/** Fixtures for the diagnostics tests: a scripted clock and simple operations. */
final class DiagFixtures {

    private DiagFixtures() {
    }

    static AbstractOperation leaf(String id) {
        return new Leaf(ModelElementId.fromString(id));
    }

    static AbstractOperation composite(AbstractOperation... children) {
        return new CompositeOperation(List.of(children));
    }

    /** A {@link TimeSource} that returns successive scripted values, then repeats the last. */
    static final class ScriptedClock implements TimeSource {
        private final Deque<Long> values = new ArrayDeque<>();
        private long last;

        ScriptedClock(long... millis) {
            for (long m : millis) {
                values.add(m);
            }
        }

        @Override
        public long nowMillis() {
            if (!values.isEmpty()) {
                last = values.poll();
            }
            return last;
        }
    }

    private static final class Leaf extends AbstractOperation {
        private final ModelElementId id;

        Leaf(ModelElementId id) {
            this.id = id;
        }

        @Override public void apply(Project project) { /* no-op fixture */ }
        @Override public AbstractOperation reverse() { return this; }
        @Override public ModelElementId modelElementId() { return id; }
    }
}
