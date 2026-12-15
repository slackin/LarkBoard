# The Anthropic SDK serializes with Jackson via reflection.
-keep class com.anthropic.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-dontwarn com.fasterxml.jackson.**
-dontwarn java.lang.invoke.**
-dontwarn org.slf4j.**
-dontwarn kotlin.reflect.jvm.internal.**
