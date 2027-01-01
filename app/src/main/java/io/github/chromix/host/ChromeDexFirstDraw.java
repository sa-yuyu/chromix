// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import org.jf.dexlib2.iface.Method;

import java.io.File;
import java.io.IOException;

import static io.github.chromix.host.ChromeDexIndex.*;

/** Offline lookup on the attach worker. Only inspect method bodies in the startup chain. */
final class ChromeDexFirstDraw {
    private ChromeDexFirstDraw() {}

    static Member locate(File browser) throws IOException {
        ChromeDexIndex index = new ChromeDexIndex();
        index.readClasses(browser);
        return locate(index);
    }

    static Member locate(ChromeDexIndex index) {
        // Do not start the lazy full instruction index here.
        Method create = unique(index.activityMethods(), m -> instance(m) && m.getName().equals("onCreate")
                && signature(m, "V", BUNDLE) && strings(m).contains("AsyncInitializationActivity.onCreate()"));
        Method signal = unique(index.methods(create.getDefiningClass()), m -> instance(m)
                && signature(m, "V") && strings(m).contains("onFirstDrawComplete"));
        // Both the direct and posted paths use the same initialization controller.
        var controller = uniqueField(fieldReferences(signal, "iget-object"),
                f -> f.getDefiningClass().equals(create.getDefiningClass()));
        var flag = uniqueField(fieldReferences(signal, "iput-boolean"),
                f -> f.getDefiningClass().equals(controller.getType()) && "Z".equals(f.getType()));
        var check = index.referenced(signal, ref -> ref.getDefiningClass().equals(controller.getType())
                && signature(ref, "V"));
        if (index.fields(controller.getDefiningClass()).stream().noneMatch(f -> !staticField(f) && f.equals(controller))
                || index.fields(flag.getDefiningClass()).stream().noneMatch(f -> !staticField(f) && f.equals(flag))
                || !instance(check) || !fieldReferences(check, "iget-boolean").contains(flag)
                || references(signal).stream().noneMatch(ref ->
                    ref.getDefiningClass().equals("Lorg/chromium/base/task/PostTask;")
                    && signature(ref, "V", "I", "Ljava/lang/Runnable;"))) {
            throw new IllegalStateException("Unrecognized first draw controller");
        }
        return Member.of(signal, false);
    }
}
