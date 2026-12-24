# LSPosed API 102 entry point loaded via META-INF/xposed/java_init.list
-keep class io.github.chromix.ChromixModule { *; }
-keep class * extends io.github.libxposed.api.XposedModule { *; }
-keep class * implements io.github.libxposed.api.XposedInterface$Hooker { *; }

# HookInstaller.Callback reflects on subclass beforeCall/afterCall(Call) overrides
-keep class io.github.chromix.host.HookInstaller$Call
-keep class io.github.chromix.host.HookInstaller$Callback { *; }
-keep class * extends io.github.chromix.host.HookInstaller$Callback {
    protected void beforeCall(io.github.chromix.host.HookInstaller$Call);
    protected void afterCall(io.github.chromix.host.HookInstaller$Call);
}

# Native JNI bridge symbols exported in libchromix_devtools.so
-keep class io.github.chromix.host.ChromeMessagePort { native <methods>; }
-keep class io.github.chromix.host.NativeDevToolsBridge {
    native <methods>;
    private static void onServiceStarted();
}

# Preserve module package name and line numbers so diagnostic stack filtering
# (startsWith("io.github.chromix")) and ModuleLog reports remain accurate.
-keeppackagenames io.github.chromix,io.github.chromix.**,com.google.re2j
-keepattributes SourceFile,LineNumberTable

# Optional compileOnly / JVM-only references inside dependencies
-dontwarn io.github.libxposed.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn org.jspecify.annotations.**
-dontwarn java.lang.invoke.StringConcatFactory

-keep class io.github.chromix.adblock.AdBlockNative { native <methods>; }
