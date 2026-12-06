# Keep defaults; the app is small. Add rules here if release builds break.

-keep class io.ktor.** { *; }
-keepclassmembers class kotlinx.coroutines.** { volatile <fields>; }
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
-keep class app.echoshow.sendspin.** { *; }
-dontwarn org.slf4j.**
-dontwarn java.lang.management.**
-dontwarn io.netty.**

# ONNX Runtime looks its classes up from native code
-keep class ai.onnxruntime.** { *; }
-keep class app.echoshow.assist.** { *; }
