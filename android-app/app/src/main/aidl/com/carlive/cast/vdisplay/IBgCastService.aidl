package com.carlive.cast.vdisplay;

import android.os.ParcelFileDescriptor;

interface IBgCastService {
    // Reserved Shizuku destroy transaction code
    void destroy() = 16777114;

    int startDisplay(in ParcelFileDescriptor frameWriteFd, int width, int height, int dpi, int fps, int quality) = 1;
    String launchApp(String packageName) = 2;
    void resizeDisplay(int width, int height, int dpi) = 3;
    void updateConfig(int fps, int quality) = 4;
    void injectTap(float normX, float normY, long durationMs) = 5;
    void injectSwipe(in float[] xs, in float[] ys, long durationMs) = 6;
    void injectNavKey(String key) = 7;
    void stopDisplay() = 8;
    String getLastError() = 9;
}
