# JNI entry points must keep their exact names (also shipped as consumer rules by :imaging:hdr).
-keep class com.patronhubdevs.intelligenthdr.imaging.hdr.NativeHdr {
    native <methods>;
}
-keepclasseswithmembernames class * {
    native <methods>;
}
# Readable crash reports from the release build: keep file/line info, hide the real source file name. Keep the generated
# app/build/outputs/mapping/release/mapping.txt for every published versionCode (needed to de-obfuscate stack traces).
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
# The JNI library calls no Java methods or fields back (no FindClass/GetMethodID in native/imaging/jni), so no further reflection keeps are needed.
