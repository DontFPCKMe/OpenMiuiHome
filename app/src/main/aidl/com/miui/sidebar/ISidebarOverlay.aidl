package com.miui.sidebar;

import com.miui.sidebar.ISidebarAnimCallback;

interface ISidebarOverlay {
    void showSidebar(int x, int y, int width, int height, int radius) = 0;
    void registerAnimCallback(ISidebarAnimCallback callback) = 1;
    boolean isSidebarShowing() = 2;
    void hideSidebar() = 3;
    boolean canShowSidebar() = 4;
    void hideSidebarWithAnim(int gesture) = 5;
}
