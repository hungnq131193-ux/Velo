package org.chromium.support_lib_boundary;

import java.util.Map;
import java.util.Set;

/** Mirror of the WebView support-library boundary interface (subset). */
public interface WebSettingsBoundaryInterface {
    void setRequestedWithHeaderOriginAllowList(Set<String> allowedOriginRules);

    void setAlgorithmicDarkeningAllowed(boolean allow);

    void setUserAgentMetadataFromMap(Map<String, Object> uaMetadata);
}
