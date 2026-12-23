# Keep the generated R8 mapping readable for crash reports; rules for libraries come from their consumer files.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Commons Compress references optional codecs (zstd-jni, XZ for Java, Brotli) that the app does not ship;
# only the ZIP format is used, so R8 may drop those references.
-dontwarn com.github.luben.zstd.**
-dontwarn org.tukaani.xz.**
-dontwarn org.brotli.dec.**

# The YouTube player and capture pages call these through addJavascriptInterface; R8 must keep the names.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
