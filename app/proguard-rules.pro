# Keep MediaPipe Tasks classes referenced via reflection in native code.
-keep class com.google.mediapipe.** { *; }
-dontwarn com.google.mediapipe.**

# CameraX uses reflection on Camera2 internal classes.
-keep class androidx.camera.** { *; }
-dontwarn androidx.camera.**

# Kotlin metadata for reflection-friendly libs.
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,Signature,InnerClasses
