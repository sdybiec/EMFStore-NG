package com.humanfactor.emf.swt.editor;

import java.util.List;
import java.util.function.Function;

import org.eclipse.jface.viewers.BaseLabelProvider;
import org.eclipse.jface.viewers.DecoratingLabelProvider;
import org.eclipse.jface.viewers.ILabelDecorator;
import org.eclipse.jface.viewers.LabelProviderChangedEvent;
import org.eclipse.swt.graphics.Image;

/**
 * The "also here" overlay for the editor tree (offline-client spec §10.5, feature 3): an {@link ILabelDecorator} that suffixes an
 * element's label with the other users present on it — the sample-shell counterpart of the RCP presence decoration.
 * It is wrapped around the tree's {@link org.eclipse.emf.edit.ui.provider.AdapterFactoryLabelProvider} in a
 * {@link DecoratingLabelProvider}, so the ItemProvider's own label and icon are kept and only a presence suffix is
 * added. The peer lookup is supplied as a function from tree element to usernames (the shell binds it to
 * {@link VellumPresence#peersAt}); {@link #changed()} fires a label-changed event to repaint when presence moves.
 */
final class PresenceLabelDecorator extends BaseLabelProvider implements ILabelDecorator {

    private final Function<Object, List<String>> peersOf;

    PresenceLabelDecorator(Function<Object, List<String>> peersOf) {
        this.peersOf = peersOf;
    }

    @Override
    public String decorateText(String text, Object element) {
        List<String> peers = peersOf.apply(element);
        if (peers == null || peers.isEmpty()) {
            return null; // no peers → returning null keeps the base label unchanged
        }
        return text + "   ● also here: " + String.join(", ", peers);
    }

    @Override
    public Image decorateImage(Image image, Object element) {
        return null; // keep the ItemProvider's icon; presence reads as a text suffix
    }

    /** Repaint every label because presence changed for some element (a peer entered, moved, or left). */
    void changed() {
        fireLabelProviderChanged(new LabelProviderChangedEvent(this));
    }
}
