package com.android.systemui.shared.recents;

import android.graphics.Rect;
import android.graphics.Region;
import android.graphics.drawable.Icon;
import android.os.Bundle;

// Keep the gaps: these ordinals are part of the SystemUI wire protocol.
oneway interface IOverviewProxy {
    void onOverviewToggle() = 6;
    void onOverviewShown(boolean fromAltTab) = 7;
    void onOverviewHidden(boolean fromAltTab, boolean fromHome) = 8;
    void onActiveNavBarRegionChanges(in Region activeRegion) = 11;
    void onInitialize(in Bundle params) = 12;
    void onAssistantAvailable(boolean available, boolean longPressEnabled) = 13;
    void onAssistantVisibilityChanged(float visibility) = 14;
    void onSystemUiStateChanged(long flags) = 16;
    void onRotationProposal(int rotation, boolean valid) = 18;
    void disable(int displayId, int state1, int state2, boolean animate) = 19;
    void onSystemBarAttributesChanged(int displayId, int behavior) = 20;
    void onNavButtonsDarkIntensityChanged(float intensity) = 22;
    void onNavigationBarLumaSamplingEnabled(int displayId, boolean enabled) = 23;
    void enterStageSplitFromRunningApp(boolean leftOrTop) = 25;
    void onTaskbarToggled() = 27;
    void onAssistantOverrideInvoked(int type) = 28;
    void onFocusNotifyAnimFinish() = 51;
    void onFocusedNotifUpdate(String packageName, in Icon icon, in Rect bounds) = 52;
    void onFocusNotifClicked() = 53;
    void onFocusIconClicked(String packageName) = 55;
    void onStatusBarLaunchAnimFinish() = 56;
}
