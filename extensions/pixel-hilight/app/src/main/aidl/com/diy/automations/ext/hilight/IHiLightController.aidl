package com.diy.automations.ext.hilight;

interface IHiLightController {
    void destroy() = 16777114;
    String applyConfig(String configJson) = 1;
    String turnOff(boolean forceClear) = 2;
    String getStatusJson() = 3;
    boolean ping() = 4;
}
