package com.xiaomi.dist.handoff;

interface IRelayCallBack {
    void onRelayError(int code) = 0;
    void onRelayComplete(int type) = 1;
}
