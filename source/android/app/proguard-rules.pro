# Noms conservés : traces d'erreur lisibles et tests sur la version distribuée.
-dontobfuscate
-keep class fr.shadoow.cmrec.** { *; }
-keep class android.print.PdfPrinter** { *; }
-keep class kotlin.** { *; }
-keep class kotlinx.coroutines.** { *; }
-dontwarn android.print.**
