package com.carlive.cast;

import android.view.Surface;

interface IVirtualDisplayBridge {
    int createDisplay(int width, int height, int dpi, in Surface surface);
    boolean resizeDisplay(int width, int height, int dpi, in Surface surface);
    int getDisplayId();
    void destroyDisplay();
    boolean launchPackageOnDisplay(String packageName);
    boolean injectTouch(int action, float x, float y, long downTime);
    boolean injectKey(int keyCode);
    void destroyService();
}
