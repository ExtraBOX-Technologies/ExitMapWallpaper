# ExitMapWallpaper uses no reflection, serialization frameworks, or JNI, so the default
# proguard-android-optimize.txt rules are sufficient. Manifest-declared components
# (activity, service, receiver) are kept automatically by AAPT-generated rules.

# Keep line numbers so a locally captured stack trace is still readable.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
