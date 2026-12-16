# Error Prone's compile-time annotations reference the desktop compiler model.
-dontwarn javax.lang.model.element.Modifier
# These platform instrumentation entry points are instantiated by Android by name.
-keep class com.qbook.reader.OptimizedSmokeRunner { *; }
-keep class com.qbook.reader.StateAuditRunner { *; }
