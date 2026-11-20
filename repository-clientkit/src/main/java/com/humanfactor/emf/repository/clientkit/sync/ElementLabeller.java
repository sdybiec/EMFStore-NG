package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.model.ModelElement;

/**
 * Labels for the change trees that only a model's own tooling can give: an element's text and image, a feature's
 * display name, a value's text. Every answer may be {@code null}, which means "no opinion", and the
 * {@link NameResolver} then uses its own metamodel-agnostic form: {@code type name}, the feature's own name, the
 * renderer's formatting.
 *
 * <p>Asked about a {@link ModelElement}, a neutral snapshot of the element, never about a live object. That one shape
 * covers every surface the same way: an element in the local project, one captured by a delete, one that arrives in an
 * update and is not local yet, one in a historical diff. It also leaves an implementation free to answer from any
 * thread, since nothing it is handed belongs to an editor.
 *
 * <p>The EMF implementation asks the EMF.Edit item providers ({@code ItemProviderLabeller} in the kit's EMF layer). A
 * host installs one with {@link ElementLabellers#install}; until then the change trees label as they always have.
 */
public interface ElementLabeller {

    /** The element's display text, such as {@code "Book A Study of Fairy Tales"}, or {@code null}. */
    String text(ModelElement element);

    /**
     * The element's image in the labeller's own currency, or {@code null}. For EMF.Edit it is what an item provider's
     * {@code getImage} returns, a URL or a composed image, which a UI turns into pixels with its own registry; the kit
     * stays free of any toolkit.
     */
    Object image(ModelElement element);

    /** The display name of {@code feature} on an element of {@code type}, such as {@code "Birth Year"}, or {@code null}. */
    String featureName(String type, String feature);

    /**
     * The display text of the datatype {@code value} of {@code feature} on an element of {@code type}, such as an
     * enumeration literal's name, or {@code null} to let the renderer format it. Strings are better left to the
     * renderer, which quotes them.
     */
    String valueText(String type, String feature, Object value);
}
