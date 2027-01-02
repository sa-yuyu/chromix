// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

/** Page and sorting choices for the lifetime of one open tab sheet. */
final class TabSheetPosition {
    private TabSheetPosition() {}

    enum Mode {
        REGULAR, PRIVATE;

        static Mode initial(boolean incognito) {
            return incognito ? PRIVATE : REGULAR;
        }

        static Mode initial(boolean incognito, Object activeGroup) {
            return incognito ? PRIVATE : REGULAR;
        }

        Mode adjacent(int step, boolean rtl) {
            int delta = rtl ? -step : step;
            if (delta == 0) return this;
            return delta > 0 ? PRIVATE : REGULAR;
        }
    }

    enum Sort { ORIGINAL, NAME, COUNT }
}
