# Keep kotlinx.serialization & ZLT models intact under R8
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class dev.mattdev0.celldeck.model.** { *; }
