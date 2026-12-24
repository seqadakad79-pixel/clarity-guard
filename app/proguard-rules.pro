# Clarity Guard ProGuard rules (v2.3 minified debug build)
# Manifest-declared components are kept by aapt rules; keep our
# package names readable for accessibility/diagnostics safety.
-keep class com.clarityguard.app.** { *; }
-dontwarn **
