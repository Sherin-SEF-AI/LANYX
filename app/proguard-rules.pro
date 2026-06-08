# LiteRT / TensorFlow Lite (classes live under org.tensorflow.lite.* in the V1 LiteRT artifact)
-keep class org.tensorflow.lite.** { *; }
-keep class com.google.ai.edge.litert.** { *; }
-dontwarn org.tensorflow.lite.**
-dontwarn com.google.ai.edge.litert.**

# ARCore
-keep class com.google.ar.core.** { *; }
-dontwarn com.google.ar.core.**

# Play services location
-keep class com.google.android.gms.location.** { *; }
-dontwarn com.google.android.gms.**

# Keep our export model field names (reflection-free, but stable for JSON readability)
-keepclassmembers class com.lanyx.mapper.export.** { *; }
