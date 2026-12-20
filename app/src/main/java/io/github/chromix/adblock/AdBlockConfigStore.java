// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import java.util.function.BooleanSupplier;
import org.json.JSONException;

/** Storage operations used by the filtering service. The owner keeps transaction and cache state. */
public interface AdBlockConfigStore {
    AdBlockConfig adBlockConfig() throws JSONException;
    long adBlockRevision();
    default boolean incognitoAdBlock() { return false; }
    void setAdBlockSiteEnabled(String site, boolean enabled) throws JSONException;
    void updateAdBlockField(String field, Object value, String expected, BooleanSupplier active) throws JSONException;
}
