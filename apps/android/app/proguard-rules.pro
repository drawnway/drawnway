# The generated bindings reach the Rust library through JNA, which looks classes and fields up
# by name.
-dontwarn java.awt.*
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { public *; }
-keep class app.drawnway.core.** { *; }
