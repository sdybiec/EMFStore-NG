package com.humanfactor.emf.repository.clientkit.sync;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.model.ModelElement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * {@link ElementLabellers}' two conditional methods, which let a component that wants labels for as long as it lives
 * (the SDK's editing sessions) neither replace a host's labeller nor take one away that it did not install.
 */
class ElementLabellersTest {

    private static ElementLabeller labeller() {
        return new ElementLabeller() {
            @Override public String text(ModelElement element) {
                return null;
            }

            @Override public Object image(ModelElement element) {
                return null;
            }

            @Override public String featureName(String type, String feature) {
                return null;
            }

            @Override public String valueText(String type, String feature, Object value) {
                return null;
            }
        };
    }

    @AfterEach
    void uninstall() {
        ElementLabellers.install(null);
    }

    @Test
    void installIfAbsentLeavesAnInstalledLabellerAlone() {
        ElementLabeller hosts = labeller();
        ElementLabeller mine = labeller();

        assertTrue(ElementLabellers.installIfAbsent(hosts));
        assertFalse(ElementLabellers.installIfAbsent(mine));
        assertSame(hosts, ElementLabellers.current());
    }

    @Test
    void uninstallTakesAwayOnlyTheLabellerItIsGiven() {
        ElementLabeller mine = labeller();
        ElementLabeller hosts = labeller();
        ElementLabellers.install(mine);
        ElementLabellers.install(hosts);

        assertFalse(ElementLabellers.uninstall(mine), "mine was replaced; it is not mine to take away");
        assertSame(hosts, ElementLabellers.current());
        assertTrue(ElementLabellers.uninstall(hosts));
        assertNull(ElementLabellers.current());
        assertFalse(ElementLabellers.uninstall(null));
    }
}
