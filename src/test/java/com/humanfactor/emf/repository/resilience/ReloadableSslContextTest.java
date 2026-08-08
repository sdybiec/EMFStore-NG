package com.humanfactor.emf.repository.resilience;

import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The hot-swappable SSL context: current() tracks reload(), and listeners (e.g. a Jetty factory) are notified. */
class ReloadableSslContextTest {

    @Test
    void reloadSwapsCurrentAndNotifiesListeners() throws Exception {
        SSLContext first = SSLContext.getDefault();
        SSLContext second = SSLContext.getInstance("TLS");
        second.init(null, null, null);

        ReloadableSslContext reloadable = new ReloadableSslContext(first);
        List<SSLContext> notified = new ArrayList<>();
        reloadable.onReload(notified::add);

        assertSame(first, reloadable.current());

        reloadable.reload(second);
        assertSame(second, reloadable.current(), "current() presents the rotated context");
        assertEquals(List.of(second), notified, "listeners are notified with the new context");

        assertThrows(IllegalArgumentException.class, () -> reloadable.reload(null));
    }
}
