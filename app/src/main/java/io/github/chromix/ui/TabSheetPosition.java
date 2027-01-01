// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

/** One window's last sheet location. Only the immutable Chrome group token is retained. */
record TabSheetPosition(Mode mode, Object group, Sort sort, int first, int offset) {
    enum Mode {
        PRIVATE, REGULAR, GROUPS;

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

    static TabSheetPosition initial(boolean incognito, Object activeGroup) {
        if (incognito) return new TabSheetPosition(Mode.PRIVATE, null, Sort.ORIGINAL, 0, 0);
        return new TabSheetPosition(activeGroup == null ? Mode.REGULAR : Mode.GROUPS,
                activeGroup, Sort.ORIGINAL, 0, 0);
    }

    TabSheetPosition restore(boolean groupExists, int count) {
        if (group != null && !groupExists) return new TabSheetPosition(Mode.GROUPS, null, sort, 0, 0);
        if (first >= count) return new TabSheetPosition(mode, group, sort, Math.max(0, count - 1), 0);
        return this;
    }
}
