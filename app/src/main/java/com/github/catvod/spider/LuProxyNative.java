package com.github.catvod.spider;

import android.util.Log;

/**
 * JNI bridge for the LuProxy server (libvideo_proxy_server_rust.so).
 * The native library exports:
 * Java_com_github_catvod_spider_LuProxyNative_StartServer
 */
public class LuProxyNative {

    private static final String TAG = "LuProxy";
    private static final String LIBRARY = "video_proxy_server_rust";
    private static final boolean LOADED = loadLibrary();

    private static boolean loadLibrary() {
        try {
            System.loadLibrary(LIBRARY);
            return true;
        } catch (Throwable e) {
            // Both armeabi-v7a and arm64-v8a are bundled; keep the app alive on unsupported ABIs.
            Log.e(TAG, "load " + LIBRARY + " failed", e);
            return false;
        }
    }

    public static boolean isLoaded() {
        return LOADED;
    }

    public native void StartServer();
}
