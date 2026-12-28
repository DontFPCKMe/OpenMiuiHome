package com.miui.miwallpaper;

import android.app.WallpaperColors;
import android.os.ParcelFileDescriptor;
import com.miui.miwallpaper.IMiuiWallpaperManagerCallback;

interface IMiuiWallpaperManagerService {
    WallpaperColors getMiuiWallpaperColors(int which) = 4;
    String getMiuiWallpaperType(int which) = 5;
    ParcelFileDescriptor getMiuiWallpaperPreview(int which) = 7;
    void registerWallpaperChangeListener(IMiuiWallpaperManagerCallback callback, int which, String packageName) = 8;
    void unRegisterWallpaperChangeListener(IMiuiWallpaperManagerCallback callback) = 9;
    Map getMiuiWallpaperPalette(int which, boolean partial, in Map regions) = 28;
    Map getMiuiLockPartWallpaperIsDeep(int which, boolean partial, in Map regions) = 29;
    boolean blurState(int which) = 32;
    boolean isMiuiWallpaperComponentUsing(int which) = 33;
}
