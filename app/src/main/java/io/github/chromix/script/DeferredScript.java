package io.github.chromix.script;

import org.json.JSONObject;

/** One late content injection per script and document. Only the transport reads cancelled. */
final class DeferredScript {
    static final String UNCONFIRMED = "injection_unconfirmed";
    enum Result { SUCCESS, NOT_SENT, FAILED }

    final ScriptStore.Entry entry;
    JSONObject config;
    volatile boolean cancelled;
    private int attempts;
    private boolean inFlight;

    DeferredScript(ScriptStore.Entry entry) { this.entry = entry; }

    boolean begin() {
        if (cancelled || inFlight) return false;
        inFlight = true;
        attempts++;
        return true;
    }

    boolean retry(Result result) {
        inFlight = false;
        if (result == Result.NOT_SENT && attempts < 3 && !cancelled) return true;
        cancelled = true;
        return false;
    }
}
