# Reglas de R8 para la versión de Google Play (optimiza y ofusca el código).

# Para que los informes de fallos (Crashlytics) y Play muestren la línea exacta del error
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Control por voz: Vosk llama a la librería nativa a través de JNA, que busca clases y
# métodos por su nombre. Si R8 los renombra o los quita, el comando de voz deja de funcionar.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { public *; }
-keep class org.vosk.** { *; }
-dontwarn java.awt.**
-dontwarn com.sun.jna.**
