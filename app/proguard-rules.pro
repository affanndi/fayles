# Jembatan JavaScript harus tetap ada namanya.
-keepclassmembers class * { @android.webkit.JavascriptInterface <methods>; }
-keepattributes JavascriptInterface,Signature,*Annotation*,InnerClasses,EnclosingMethod

# NewPipeExtractor (memakai refleksi & Rhino untuk mendekode tanda tangan YouTube)
-keep class org.schabi.newpipe.extractor.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.** { *; }
-keep class com.grack.nanojson.** { *; }
-keep class org.jsoup.** { *; }
-dontwarn org.mozilla.javascript.**
-dontwarn org.mozilla.classfile.**
-dontwarn javax.script.**
-dontwarn java.beans.**
-dontwarn jdk.dynalink.**
-dontwarn org.jsoup.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn org.checkerframework.**
-dontwarn edu.umd.cs.findbugs.annotations.**
-dontwarn javax.annotation.**
-dontwarn org.slf4j.**
-dontwarn java.lang.invoke.**
-ignorewarnings

-keep class com.google.zxing.** { *; }
-dontwarn com.google.android.gms.**
