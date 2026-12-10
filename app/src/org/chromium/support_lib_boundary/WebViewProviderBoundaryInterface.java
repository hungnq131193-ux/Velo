package org.chromium.support_lib_boundary;

import java.lang.reflect.InvocationHandler;

/** Mirror of the WebView support-library boundary interface (subset). */
public interface WebViewProviderBoundaryInterface {
    InvocationHandler addDocumentStartJavaScript(String script, String[] allowedOriginRules);
}
