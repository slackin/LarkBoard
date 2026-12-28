# R8's rules for release builds. The Anthropic SDK, ML Kit, Compose and the others bring their own.

# Stack traces that can be read back with the mapping, which goes to Play inside the bundle.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# LiteRT-LM's native code finds these by name and says nothing about it.
-keep class com.google.ai.edge.litertlm.** { *; }
