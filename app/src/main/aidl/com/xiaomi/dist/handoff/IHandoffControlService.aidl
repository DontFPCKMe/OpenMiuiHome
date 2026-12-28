package com.xiaomi.dist.handoff;

import com.xiaomi.dist.handoff.IActiveLocalHandoffTaskListener;
import com.xiaomi.dist.handoff.IRelayCallBack;
import com.xiaomi.dist.handoff.parcel.LocalHandoffTask;

interface IHandoffControlService {
    LocalHandoffTask[] queryActiveLocalHandoffTask() = 0;
    int registerActiveLocalHandoffTaskListener(IActiveLocalHandoffTaskListener listener) = 1;
    void unregisterActiveLocalHandoffTaskListener(int id) = 2;
    void startTransferSessionToLocal(int id, IRelayCallBack callback) = 3;
}
