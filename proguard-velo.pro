# R8 shrinking & bytecode optimization rules for Velo Browser.
# Keeps class/method names readable for crash reports & bytecode verification gates while stripping
# unused classes, methods, fields, and build-only helpers.

-dontobfuscate
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable

# All Android components (also covered by aapt2 --proguard)
-keep public class * extends android.app.Application {
    public <init>();
}
-keep public class * extends android.app.Activity {
    public <init>();
}
-keep public class * extends android.app.Service {
    public <init>();
}
-keep public class * extends android.content.ContentProvider {
    public <init>();
}

# Custom View constructors if inflated via reflection
-keepclassmembers public class * extends android.view.View {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
    public void set*(***);
    public *** get*();
}

# WebView JavaScript bridges (@JavascriptInterface is checked via runtime reflection by Chromium)
-keepclasseswithmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Chromium WebView support-lib boundary interfaces invoked via dynamic Proxy & Method reflection
-keep interface org.chromium.support_lib_boundary.** { *; }
-keep class org.chromium.support_lib_boundary.** { *; }

# Core architectural entry points verified by bytecode packaging gates (unused members may still shrink)
-keep class com.velo.browser.VeloBrowserActivity
-keep class com.velo.browser.VeloIncognitoActivity
-keep class com.velo.browser.PipIsolationController
-keep class com.velo.browser.JsBridgeGuard
-keep class com.velo.browser.ShieldsEngine
-keep class com.velo.browser.VeloDnsVpnService
-keep class com.velo.browser.VeloApp
-keep class com.velo.browser.PullToRefreshLayout
-keep class com.velo.browser.VeloDownloadsActivity
-keep class com.velo.browser.VeloUpdateManager
-keep class com.velo.browser.VeloHlsDownloader
-keep class com.velo.browser.VeloYoutubeExtractor
-keep class com.velo.browser.VeloDownloadNotifier
-keep class com.velo.browser.VeloGoogleSyncManager
-keep class com.velo.browser.VeloGoogleSyncActivity
-keep class com.velo.browser.MiniJson
