package com.miui.launcher.overlay;

import android.os.Bundle;
import android.content.Intent;
import android.content.res.Configuration;
import com.miui.launcher.overlay.ILauncherOverlayCallback;

interface ILauncherOverlay {
    Bundle call(String method, String arg, in Bundle extras);
    oneway void startScroll();
    oneway void onScroll(float progress);
    oneway void endScroll();
    oneway void windowAttached(in Bundle parameters, ILauncherOverlayCallback callback);
    oneway void windowDetached(boolean changingConfiguration);
    oneway void closeOverlay(int flags);
    oneway void openOverlay(int flags);
    oneway void setActivityState(int state);
    oneway void onNewIntent(in Intent intent);
    oneway void setScale(float scale);
    oneway void setAlpha(float alpha);
    oneway void setAlphaAndScale(float alpha, float scale);
    oneway void onMultiWindowModeChanged(boolean inMultiWindowMode, in Configuration configuration);
    oneway void invoke(String method, String arg, in Bundle extras);
}
