// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import java.lang.reflect.Field;
import java.util.Objects;
import java.util.function.Supplier;

/** Mirrors AppMenuPropertiesDelegateImpl.getMenuItems(), inlined in Chrome's presenter. */
final class BottomBarMenuModel {
    private BottomBarMenuModel() {}

    static Object build(Object delegate, Field position, Field inserted, Field currentList,
            Supplier<Object> builder) throws IllegalAccessException {
        position.setInt(delegate, -1);
        inserted.setBoolean(delegate, false);
        boolean published = false;
        try {
            Object list = Objects.requireNonNull(builder.get(), "Missing app menu model");
            currentList.set(delegate, list);
            published = true;
            return list;
        } finally {
            // A failing build can already have registered a readability listener.
            if (!published) position.setInt(delegate, -1);
        }
    }
}
