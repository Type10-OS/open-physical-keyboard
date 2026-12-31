// SPDX-License-Identifier: MIT

package org.type10.keyboard;

/** How a key is pressed. Letters have a short and a long press, other keys the last three. */
enum Press {
    SHORT("short"),
    PRESS("press"),
    LONG("long"),
    DOUBLE("double");

    /** Its name in the file and in calls of the provider. */
    final String id;

    Press(String id) {
        this.id = id;
    }
}
