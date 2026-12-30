# Keep JNA reflection hooks used by UniFFI Kotlin bindings
-keep class com.sun.jna.** { *; }
-keepclassmembers class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }

# Keep generated UniFFI bindings and native symbols
-keep class uniffi.nios_crypto.** { *; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
