package dev.jdtech.mpv;

import android.content.Context;
import android.view.Surface;

import java.util.ArrayList;
import java.util.List;

public class MPVLib {

    private static final List<EventObserver> observers = new ArrayList<>();
    private static final List<LogObserver> log_observers = new ArrayList<>();

    public static final int MPV_FORMAT_NONE = 0;
    public static final int MPV_FORMAT_STRING = 1;
    public static final int MPV_FORMAT_OSD_STRING = 2;
    public static final int MPV_FORMAT_FLAG = 3;
    public static final int MPV_FORMAT_INT64 = 4;
    public static final int MPV_FORMAT_DOUBLE = 5;
    public static final int MPV_FORMAT_NODE = 6;
    public static final int MPV_FORMAT_NODE_ARRAY = 7;
    public static final int MPV_FORMAT_NODE_MAP = 8;
    public static final int MPV_FORMAT_BYTE_ARRAY = 9;

    public static final int MPV_EVENT_NONE = 0;
    public static final int MPV_EVENT_SHUTDOWN = 1;
    public static final int MPV_EVENT_LOG_MESSAGE = 2;
    public static final int MPV_EVENT_GET_PROPERTY_REPLY = 3;
    public static final int MPV_EVENT_SET_PROPERTY_REPLY = 4;
    public static final int MPV_EVENT_COMMAND_REPLY = 5;
    public static final int MPV_EVENT_START_FILE = 6;
    public static final int MPV_EVENT_END_FILE = 7;
    public static final int MPV_EVENT_FILE_LOADED = 8;
    public static final int MPV_EVENT_CLIENT_MESSAGE = 16;
    public static final int MPV_EVENT_VIDEO_RECONFIG = 17;
    public static final int MPV_EVENT_AUDIO_RECONFIG = 18;
    public static final int MPV_EVENT_SEEK = 20;
    public static final int MPV_EVENT_PLAYBACK_RESTART = 21;
    public static final int MPV_EVENT_PROPERTY_CHANGE = 22;
    public static final int MPV_EVENT_QUEUE_OVERFLOW = 24;
    public static final int MPV_EVENT_HOOK = 25;

    public static final int MPV_LOG_LEVEL_NONE = 0;
    public static final int MPV_LOG_LEVEL_FATAL = 10;
    public static final int MPV_LOG_LEVEL_ERROR = 20;
    public static final int MPV_LOG_LEVEL_WARN = 30;
    public static final int MPV_LOG_LEVEL_INFO = 40;
    public static final int MPV_LOG_LEVEL_V = 50;
    public static final int MPV_LOG_LEVEL_DEBUG = 60;
    public static final int MPV_LOG_LEVEL_TRACE = 70;

    static {
        System.loadLibrary("mpv");
        System.loadLibrary("mpvplayer");
    }

    public static native void create(Context context);

    public static native void init();

    public static native void destroy();

    public static native void attachSurface(Surface surface);

    public static native void detachSurface();

    public static native void command(String[] command);

    public static native int setOptionString(String name, String value);

    public static native Integer getPropertyInt(String name);

    public static native void setPropertyInt(String name, Integer value);

    public static native Double getPropertyDouble(String name);

    public static native void setPropertyDouble(String name, Double value);

    public static native Boolean getPropertyBoolean(String name);

    public static native void setPropertyBoolean(String name, Boolean value);

    public static native String getPropertyString(String name);

    public static native void setPropertyString(String name, String value);

    public static native void observeProperty(String name, int format);

    public static void addObserver(EventObserver observer) {
        synchronized (observers) {
            observers.add(observer);
        }
    }

    public static void removeObserver(EventObserver observer) {
        synchronized (observers) {
            observers.remove(observer);
        }
    }

    private static List<EventObserver> snapshotObservers() {
        synchronized (observers) {
            return new ArrayList<>(observers);
        }
    }

    private static List<LogObserver> snapshotLogObservers() {
        synchronized (log_observers) {
            return new ArrayList<>(log_observers);
        }
    }

    public static void eventProperty(String name, long value) {
        for (EventObserver observer : snapshotObservers()) {
            observer.eventProperty(name, value);
        }
    }

    public static void eventProperty(String name, double value) {
        for (EventObserver observer : snapshotObservers()) {
            observer.eventProperty(name, value);
        }
    }

    public static void eventProperty(String name, boolean value) {
        for (EventObserver observer : snapshotObservers()) {
            observer.eventProperty(name, value);
        }
    }

    public static void eventProperty(String name, String value) {
        for (EventObserver observer : snapshotObservers()) {
            observer.eventProperty(name, value);
        }
    }

    public static void eventProperty(String name) {
        for (EventObserver observer : snapshotObservers()) {
            observer.eventProperty(name);
        }
    }

    public static void event(int event) {
        for (EventObserver observer : snapshotObservers()) {
            observer.event(event);
        }
    }

    public static void addLogObserver(LogObserver observer) {
        synchronized (log_observers) {
            log_observers.add(observer);
        }
    }

    public static void removeLogObserver(LogObserver observer) {
        synchronized (log_observers) {
            log_observers.remove(observer);
        }
    }

    public static void logMessage(String prefix, int level, String text) {
        for (LogObserver observer : snapshotLogObservers()) {
            observer.logMessage(prefix, level, text);
        }
    }

    public interface EventObserver {
        void eventProperty(String name);

        void eventProperty(String name, long value);

        void eventProperty(String name, double value);

        void eventProperty(String name, boolean value);

        void eventProperty(String name, String value);

        void event(int event);
    }

    public interface LogObserver {
        void logMessage(String prefix, int level, String text);
    }
}
