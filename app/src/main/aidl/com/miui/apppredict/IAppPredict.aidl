package com.miui.apppredict;

import com.miui.apppredict.IAppPredictCallBack;

interface IAppPredict {
    void getAppPredictList(String packageName, IAppPredictCallBack callback) = 0;
    void register(String packageName) = 1;
}
