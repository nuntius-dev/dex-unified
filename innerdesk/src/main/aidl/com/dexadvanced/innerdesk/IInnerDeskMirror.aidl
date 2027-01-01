/*
 * Copyright (C) 2026 Alexandru and the InnerDesk contributors.
 * Adapted for DeX Unified: renamed from IMirrorService; removed exec(String)
 * and the daemon binder channel; runs as a Shizuku UserService (UID 2000).
 * Licensed under AGPL-3.0-or-later; see innerdesk/LICENSE-AGPL-3.0.
 */
package com.dexadvanced.innerdesk;

import android.view.Surface;
import android.view.SurfaceControl;

interface IInnerDeskMirror {
    String startMirror(int displayId, in Surface surface, in SurfaceControl parent, int width, int height, int dpi);
    oneway void injectPointer(int displayId, int action, float x, float y, long downTime, long eventTime);
    oneway void injectScroll(int displayId, float x, float y, float hScroll, float vScroll);
    oneway void injectFingers(int displayId, int action, int pointerCount, in float[] x, in float[] y, long downTime, long eventTime);
    oneway void injectMouse(int displayId, int action, float x, float y, long downTime, long eventTime);
    oneway void injectMouseButtons(int displayId, int action, float x, float y, long downTime, long eventTime, int buttons);
    oneway void injectKey(int displayId, int action, int keyCode);
    oneway void injectText(int displayId, String text);
    String setDisplayImePolicy(int displayId, int policy);
    String getSetting(String namespace, String key);
    String putSetting(String namespace, String key, String value);
    String deleteSetting(String namespace, String key);
    String amBroadcast(String action);
    String startFlexService();
    String startFlexActivity();
    int ping();
    void stopMirror();
    void destroy();
}
