package com.carlive.cast.vdisplay;

import android.os.ParcelFileDescriptor;

interface IBgCastService {
    // Reserved Shizuku destroy transaction code
    void destroy() = 16777114;

    boolean attachFramePipe(in ParcelFileDescriptor frameWriteFd) = 1;
    int startSlotDisplay(int slotId, int width, int height, int dpi, int fps, int quality) = 2;
    String launchAppOnSlot(int slotId, String packageName) = 3;
    void resizeSlotDisplay(int slotId, int width, int height, int dpi) = 4;
    void updateSlotConfig(int slotId, int fps, int quality) = 5;
    void injectTapOnSlot(int slotId, float normX, float normY, long durationMs) = 6;
    void injectSwipeOnSlot(int slotId, in float[] xs, in float[] ys, long durationMs) = 7;
    void injectNavKeyOnSlot(int slotId, String key) = 8;
    void stopSlotDisplay(int slotId) = 9;
    void stopAllDisplays() = 10;
    String getLastError() = 11;
    boolean setPhysicalScreenPower(boolean screenOn) = 12;
}
