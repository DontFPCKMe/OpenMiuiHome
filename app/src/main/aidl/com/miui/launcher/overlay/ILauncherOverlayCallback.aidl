package com.miui.launcher.overlay;

import android.os.Bundle;

interface ILauncherOverlayCallback {
    Bundle call(String method, String arg, in Bundle extras);
    oneway void overlayScrollStart(float progress);
    oneway void overlayScrollChanged(float progress);
    oneway void overlayScrollEnd(float progress);
    oneway void overlayStatusChanged(int status);
    oneway void invoke(String method, String arg, in Bundle extras);
}
