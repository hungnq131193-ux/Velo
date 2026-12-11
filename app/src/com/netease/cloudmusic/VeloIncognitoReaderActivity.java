package com.netease.cloudmusic;

/** Reader screen for incognito tabs: runs in the incognito process and blocks screenshots. */
public final class VeloIncognitoReaderActivity extends VeloReaderActivity {
    @Override
    protected boolean isIncognitoReader() {
        return true;
    }
}
