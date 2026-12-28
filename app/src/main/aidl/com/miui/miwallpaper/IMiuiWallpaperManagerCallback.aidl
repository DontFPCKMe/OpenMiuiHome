package com.miui.miwallpaper;

import android.app.WallpaperColors;

oneway interface IMiuiWallpaperManagerCallback {
    void onWallpaperChanged(in WallpaperColors colors, String type, int which);
    void onPartColorComputeComplete(in Map colors, in Map palette, int which);
    void onWallpaperFirstFrameRendered(int which);
    void onDrawFrameEnd();
}
