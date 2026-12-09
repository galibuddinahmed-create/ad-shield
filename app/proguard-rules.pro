# Enum names are saved in SharedPreferences and matched in E2E log checks.
-keepclassmembers enum com.gahmed.adshield.State { *; }
-keepclassmembers enum com.gahmed.adshield.Strength { *; }
-keepclassmembers enum com.gahmed.adshield.LookupMode { *; }
-keepclassmembers enum com.gahmed.adshield.Mode { *; }
-keepclassmembers enum com.gahmed.adshield.ThemeMode { *; }
-keep class go.** { *; }
-keep class io.nekohasekai.libbox.** { *; }
-dontwarn go.**
-dontwarn io.nekohasekai.libbox.**
