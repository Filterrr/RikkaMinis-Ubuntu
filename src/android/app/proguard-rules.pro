# Tink references errorprone annotations that aren't shipped at runtime
-dontwarn com.google.errorprone.annotations.**

# [T-agent-file-tools] pdfbox-android loads fonts/CMaps reflectively and its
# transitive BouncyCastle provider is looked up by class name — keep both and
# silence optional JDK-only references so R8 does not strip them.
-keep class com.tom_roush.pdfbox.** { *; }
-dontwarn com.tom_roush.pdfbox.**
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**

# Native ONNX entry points and JNI callbacks must retain their names.
-keep class ai.onnxruntime.** { *; }
