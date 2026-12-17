# Roots of classes.dex, the only dex file Android 2.3 - 4.4 loads. Everything reachable from here follows.
-keep class com.serienstream.app.App { *; }
-keep class com.serienstream.app.DownloadService { *; }
-keep class com.serienstream.app.Legacy** { *; }
# small, and not worth finding out at runtime that a rarely used part is missing
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
-keep class org.jsoup.** { *; }
