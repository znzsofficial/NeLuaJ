# Preserve the provider loaded by ServiceLoader and the entry points verified in DEX.
-keep class org.luajvm.android.runtime.AndroidCoroutineThreads { public <init>(); }
-keep class com.nekolaska.generated.** { public static long run(); }
