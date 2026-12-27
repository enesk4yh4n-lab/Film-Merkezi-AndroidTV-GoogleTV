# The release instrumentation runner shares this app dependency. AGP omits it
# from the test APK, so retain it only in the isolated SDK acceptance build.
-keep class androidx.tracing.** { *; }
# Instrumentation uses these test seams directly; production builds still
# optimize their private implementation. They are not plugin ABI exports.
-keep class app.filmmerkezi.tv.NetworkPermissionGate { *; }
-keep class app.filmmerkezi.tv.PlaybackSession { *; }
