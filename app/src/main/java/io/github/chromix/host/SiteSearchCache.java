// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import java.lang.reflect.Method;
import java.util.HashMap;

/** One process-local override in Chromium's ValuesReturned.sBoolValues. */
final class SiteSearchCache {
    static final String KEY = "Chrome.Flags.CachedFlag." + ChromeCommandLineFeatures.SITE_SEARCH_FEATURE;
    private final HashMap<String, Boolean> values;
    private final Boolean previous;

    private SiteSearchCache(HashMap<String, Boolean> values, Boolean previous) {
        this.values = values;
        this.previous = previous;
    }

    @SuppressWarnings("unchecked")
    static SiteSearchCache enable() throws ReflectiveOperationException {
        Object flag = ChromeHostResolver.requireField("site_search_flag_field").get(null);
        Object key = ChromeHostResolver.require("site_search_flag_key").invoke(flag);
        Object cache = ChromeHostResolver.requireField("site_search_flag_cache").get(null);
        Method enabled = ChromeHostResolver.require("site_search_flag_enabled");
        if (cache == null || cache.getClass() != HashMap.class)
            throw new IllegalStateException("Unexpected flag cache type");
        return apply((HashMap<String, Boolean>) cache, key, () -> Boolean.TRUE.equals(enabled.invoke(flag)));
    }

    interface Verify { boolean read() throws ReflectiveOperationException; }

    static SiteSearchCache apply(HashMap<String, Boolean> values, Object key, Verify verify)
            throws ReflectiveOperationException {
        if (!KEY.equals(key)) throw new IllegalStateException("Unexpected site search key");
        SiteSearchCache override;
        synchronized (values) {
            Boolean previous = values.get(KEY);
            if (previous == null && values.containsKey(KEY)) throw new IllegalStateException("Invalid cached flag");
            override = new SiteSearchCache(values, previous);
            values.put(KEY, true);
        }
        // isEnabled() checks safe mode before entering the map lock. Preserve that lock order.
        boolean verified = false;
        try {
            verified = verify.read();
            if (!verified) throw new IllegalStateException("Site search override ineffective");
            return override;
        } finally {
            if (!verified) override.restore();
        }
    }

    void restore() {
        synchronized (values) {
            if (!Boolean.TRUE.equals(values.get(KEY))) return;
            if (previous == null) values.remove(KEY);
            else values.put(KEY, previous);
        }
    }
}
