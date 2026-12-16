# Keep MediaPipe Tasks classes referenced via reflection in native code.
-keep class com.google.mediapipe.** { *; }
-dontwarn com.google.mediapipe.**

# MediaPipe's Graph uses Flogger, which finds its caller by walking the stack
# and matching its own class names. If R8 renames them, Flogger throws
# "no caller found on the stack" and the service crashes on start.
-keep class com.google.common.flogger.** { *; }
-dontwarn com.google.common.flogger.**

# MediaPipe passes protobuf-lite messages to native code by reflection.
-keep class * extends com.google.protobuf.GeneratedMessageLite { *; }

# Kotlin metadata for reflection-friendly libs.
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,Signature,InnerClasses
