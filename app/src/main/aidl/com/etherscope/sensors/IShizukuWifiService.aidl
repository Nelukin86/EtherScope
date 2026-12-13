package com.etherscope.sensors;

interface IShizukuWifiService {
    int setWifiScanThrottle(boolean enabled);
    String getLastError();
    void destroy();
}
