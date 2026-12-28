package com.android.settings.aidl;

import com.android.settings.aidl.ISetupWizardCallback;

interface ISetupWizard {
    void sendMessage(String message);
    void registerCallback(ISetupWizardCallback callback);
    void unregisterCallback(ISetupWizardCallback callback);
}
