package org.chromium.support_lib_boundary;

import android.webkit.WebSettings;
import java.lang.reflect.InvocationHandler;

/** Mirror of the WebView support-library boundary interface (subset). */
public interface WebkitToCompatConverterBoundaryInterface {
    InvocationHandler convertSettings(WebSettings webSettings);
}
