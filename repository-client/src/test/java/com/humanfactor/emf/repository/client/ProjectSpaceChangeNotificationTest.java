package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.version.VersionId;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The change-notification seams: the single {@code onChange} primary slot and the {@code addChangeListener} observers. */
class ProjectSpaceChangeNotificationTest {

    private final ModelElementId book = ModelElementId.fromString("book");

    private static ProjectSpace space() {
        return new ProjectSpace("p1", new InMemoryProject(), VersionId.of("v1"));
    }

    @Test
    void primaryAndAllObserversFireOnEachTopLevelRecordAndRemoveDetaches() {
        ProjectSpace ps = space();
        AtomicInteger primary = new AtomicInteger();
        AtomicInteger a = new AtomicInteger();
        AtomicInteger b = new AtomicInteger();
        ps.onChange(primary::incrementAndGet);
        Runnable la = a::incrementAndGet;
        ps.addChangeListener(la);
        ps.addChangeListener(b::incrementAndGet);

        ApiChangeRecorder rec = new ApiChangeRecorder();
        rec.install(ps);
        rec.create(ModelElement.create(book, "Book")); // top-level op #1
        rec.setAttribute(book, "title", "EMF");          // top-level op #2

        assertEquals(2, primary.get());
        assertEquals(2, a.get());
        assertEquals(2, b.get());

        ps.removeChangeListener(la);
        rec.setAttribute(book, "title", "EMF, 2nd ed");  // op #3
        assertEquals(3, primary.get());
        assertEquals(2, a.get(), "a removed observer no longer fires");
        assertEquals(3, b.get());
    }

    @Test
    void onChangeReplacesOnlyThePrimarySlotNotTheObservers() {
        ProjectSpace ps = space();
        AtomicInteger first = new AtomicInteger();
        AtomicInteger second = new AtomicInteger();
        AtomicInteger observer = new AtomicInteger();
        ps.onChange(first::incrementAndGet);
        ps.addChangeListener(observer::incrementAndGet);
        ps.onChange(second::incrementAndGet); // replaces the primary slot; the observer is untouched

        ApiChangeRecorder rec = new ApiChangeRecorder();
        rec.install(ps);
        rec.create(ModelElement.create(book, "Book"));

        assertEquals(0, first.get(), "the replaced primary listener no longer fires");
        assertEquals(1, second.get());
        assertEquals(1, observer.get());
    }
}
