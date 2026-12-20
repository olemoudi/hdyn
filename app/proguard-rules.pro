# Stack traces in the diagnostic log must stay readable.
-keepattributes SourceFile,LineNumberTable
-dontobfuscate
# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class **$$serializer { *; }
-keepclasseswithmembers class * { kotlinx.serialization.KSerializer serializer(...); }
# osmdroid reaches optional dependencies it does not declare.
-dontwarn org.osmdroid.**
