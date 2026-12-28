package com.xiaomi.dist.handoff;

import com.xiaomi.dist.handoff.parcel.LocalHandoffTask;

interface IActiveLocalHandoffTaskListener {
    void onLocalHandoffTaskUpdate(in LocalHandoffTask[] tasks) = 0;
}
