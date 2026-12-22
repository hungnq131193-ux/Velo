package com.velo.browser;

import android.os.Bundle;
import android.view.WindowManager;

/** Downloads of the incognito session: runs in the incognito process, where that list lives, and blocks screenshots. */
public final class VeloIncognitoDownloadsActivity extends VeloDownloadsActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }
}
