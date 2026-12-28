package com.android.wm.shell.multitasking.miuidesktopmode;

interface IMiuiDesktopMode {
    void freeformToElude() = 0;
    void freeformEludeToShow() = 1;
    void freeformKillAll() = 2;
    int getMaxNumFreeformDesktopMode() = 3;
    void hideDesktopApps(in int[] ids) = 4;
    boolean freeformEludeToShowIfNeed(boolean clearLastTask) = 5;
}
