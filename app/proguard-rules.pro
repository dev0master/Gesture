# Keep MediaPipe Tasks classes referenced via reflection in native code.
-keep class com.google.mediapipe.** { *; }
-dontwarn com.google.mediapipe.**

# Kotlin metadata for reflection-friendly libs.
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,Signature,InnerClasses
