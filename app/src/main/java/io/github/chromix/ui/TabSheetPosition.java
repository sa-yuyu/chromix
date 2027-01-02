// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

/** Page and sorting choices for the lifetime of one open tab sheet. */
final class TabSheetPosition {
    private TabSheetPosition() {}

    enum Mode {
        PRIVATE, REGULAR, GROUPS;

        static Mode initial(boolean incognito, Object activeGroup) {
            if (incognito) return PRIVATE;
            return activeGroup == null ? REGULAR : GROUPS;
        }

        Mode adjacent(int step, boolean rtl) {
            int delta = rtl ? -step : step;
            if (delta == 0) return this;
            return switch (this) {
                case PRIVATE -> delta > 0 ? REGULAR : this;
                case REGULAR -> delta > 0 ? GROUPS : PRIVATE;
                case GROUPS -> delta < 0 ? REGULAR : this;
            };
        }
    }
    enum Sort { ORIGINAL, NAME, COUNT }
}
