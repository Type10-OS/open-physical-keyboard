// SPDX-License-Identifier: MIT

package org.type10.keyboard;

/** What a press does. */
sealed interface Action {
    /**
     * Opens an app.
     *
     * @param component package and class, such as {@code org.example.mail/.Main}
     * @param work whether it is the app of the work profile
     */
    record App(String component, boolean work) implements Action {}

    /** Shows or calls the number of a contact. */
    record Contact(String name, String number) implements Action {}

    /** Runs a {@link SystemAction}, or after {@link #EXTRA} a receiver that the phone offers. */
    record Do(String name) implements Action {}

    String EXTRA = "extra:";

    /** Whether it may run behind the lock screen, where no app opens. */
    default boolean whenLocked() {
        SystemAction action = system();
        return action != null && action.whenLocked;
    }

    /** Whether it may run with the display off, see {@link SystemAction#whenDark}. */
    default boolean whenDark() {
        SystemAction action = system();
        return action != null && action.whenDark;
    }

    private SystemAction system() {
        return this instanceof Do action ? SystemAction.of(action.name) : null;
    }
}
