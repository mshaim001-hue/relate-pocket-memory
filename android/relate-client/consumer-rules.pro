# JNA looks up native methods by name. The Relate client is called through JNA.
-keep class com.sun.jna.** { *; }
-keep class ai.relatedb.** { *; }
-dontwarn com.sun.jna.**
