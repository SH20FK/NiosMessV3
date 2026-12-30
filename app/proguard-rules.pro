# JNA & UniFFI consumer rules are merged from :core:crypto-rust
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# JNA's optional desktop window helpers are unreachable from the Android bindings.
-dontwarn java.awt.Component
-dontwarn java.awt.GraphicsEnvironment
-dontwarn java.awt.HeadlessException
-dontwarn java.awt.Window
