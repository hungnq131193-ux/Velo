package org.chromium.support_lib_boundary;

import android.webkit.WebView;
import java.lang.reflect.InvocationHandler;

/**
 * Mirror of the WebView support-library boundary interface (only the calls Velo uses). The WebView
 * package resolves calls by this exact class + method name, so names and signatures must not change.
 */
public interface WebViewProviderFactoryBoundaryInterface {
    InvocationHandler createWebView(WebView webview);

    InvocationHandler getWebkitToCompatConverter();

    String[] getSupportedFeatures();

    InvocationHandler getProxyController();
}
