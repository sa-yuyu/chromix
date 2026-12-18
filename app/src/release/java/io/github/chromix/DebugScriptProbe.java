package io.github.chromix;

import io.github.chromix.adblock.AdBlockService;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.script.ScriptEngine;
import java.util.Map;

final class DebugScriptProbe {
    static void install(Context app, ScriptEngine engine, Map<Object, ScriptEngine> owners, ModuleLog log,
                        AdBlockService adblock, ApplicationInfo module) {}
}
