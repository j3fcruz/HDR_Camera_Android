# JNI: libphcie_jni.so binds to these EXACT class/method names. R8 must not rename, strip or inline them,
# otherwise release builds fail at runtime with UnsatisfiedLinkError while debug builds work.
-keep class com.patronhubdevs.intelligenthdr.imaging.hdr.NativeHdr {
    native <methods>;
}
-keepclasseswithmembernames class * {
    native <methods>;
}
