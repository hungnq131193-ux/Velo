package org.chromium.support_lib_boundary;

import java.util.concurrent.Executor;

/**
 * Mirror of the WebView support-library proxy controller (androidx.webkit ProxyController). The WebView
 * package resolves calls by this exact method name and parameter list.
 */
public interface ProxyControllerBoundaryInterface {
    void setProxyOverride(String[][] proxyRules, String[] bypassRules, Runnable listener, Executor executor);

    void setProxyOverride(String[][] proxyRules, String[] bypassRules, Runnable listener, Executor executor,
                          boolean reverseBypass);

    void clearProxyOverride(Runnable listener, Executor executor);
}
