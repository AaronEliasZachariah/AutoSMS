# Keep stack traces useful in Play Console crash reports.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Conservative protection for Parcelable and Room models for 1.9.3.
# Room supplies consumer rules and generated DAO code references fields directly.
-keep class com.elias.autosms.data.** { *; }
