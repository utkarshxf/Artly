# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# Agora RTC (audio / video calls): its native code calls back into these classes by name
-keep class io.agora.** { *; }
-keep interface io.agora.** { *; }
-dontwarn io.agora.**

# Call endpoints: Gson fills these models by reflection, so their field names are the JSON keys
-keep class com.orion.templete.data.model.call.** { *; }

# --- R8 configuration added 2026-12-14 (branch r8/minify) ---
#
# What this app reflects over, and therefore what must survive renaming:
# 1. Gson fills the DTOs in com.orion.templete.data.model from JSON. Only ArtworkDTO carries @SerializedName
#    annotations; everywhere else Gson matches JSON keys to the Kotlin field names, so those names must be kept.
#    Class names may still be obfuscated, because Gson resolves types from Class objects, not from strings.
# 2. Generic type information is needed by Gson and Retrofit, and annotations by both.
-keepattributes Signature,RuntimeVisibleAnnotations,AnnotationDefault,InnerClasses,EnclosingMethod

-keepclassmembers,allowobfuscation class com.orion.templete.data.model.** {
    <fields>;
}
# Enum constants are matched by name when Gson reads a JSON value.
-keepclassmembers,allowobfuscation enum com.orion.templete.data.model.** {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Line numbers are kept on purpose: the app ships no crash-reporting SDK, so a stack trace from Play Console is
# the only crash evidence we get, and it is unreadable without this.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# 3. Freshchat is initialised from MyApplication and opened from the drawer. Its SDK resolves parts of its own
#    configuration and UI by reflection; this keep is scoped to its public package rather than the whole SDK.
-keep class com.freshchat.consumer.sdk.Freshchat { *; }
-keep class com.freshchat.consumer.sdk.FreshchatConfig { *; }
-keep class com.freshchat.consumer.sdk.FreshchatUser { *; }
-dontwarn com.freshchat.**

# 4. Retrofit, Room, Hilt, Firebase, Compose, Lottie, Coil and Mixpanel ship their own consumer rules in their
#    artifacts; R8 applies those automatically, so they are not repeated here.
