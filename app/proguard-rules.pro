# Keep stack traces useful in Play Console crash reports.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ---- Room ----
# Generated DAO impls reference our entities by name; without this, R8 can
# strip fields and Room runtime fails with "missing column".
-keep class com.elias.autosms.data.** { *; }

# ---- Our Parcelable data classes (passed via Intent extras) ----
-keep class com.elias.autosms.data.SmsSchedule { *; }
