package com.market.sdk;

import android.os.ResultReceiver;

interface IMarketService {
    void getCategoryV2(in String[] packageNames, in ResultReceiver callback) = 12;
}
