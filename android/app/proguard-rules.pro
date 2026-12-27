# The core is called through JNA, which finds classes, fields and methods by their names.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class com.example.ecolink.core.** { *; }
-dontwarn java.awt.**

# Called from the native code of SQLCipher.
-keep class net.zetetic.database.** { *; }

# The source is public, so names stay readable in error reports.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable
