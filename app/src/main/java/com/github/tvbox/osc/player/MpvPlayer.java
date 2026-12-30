package com.github.tvbox.osc.player;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.graphics.Rect;
import android.view.Surface;
import android.view.SurfaceHolder;

import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.LOG;
import com.orhanobut.hawk.Hawk;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import dev.jdtech.mpv.MPVLib;
import xyz.doikki.videoplayer.exo.ExoMediaSourceHelper;
import xyz.doikki.videoplayer.player.AbstractPlayer;

public class MpvPlayer extends AbstractPlayer {

    private static final String DEFAULT_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/138.0.0.0 Safari/537.36";

    // libmpv context is global in the JNI bridge, so only one MpvPlayer may be alive at a time.
    private static final Object sMpvLock = new Object();
    private static MpvPlayer sActivePlayer;

    private final Context mAppContext;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    private volatile boolean mReleased;
    private volatile boolean mPrepared;
    private volatile boolean mPlaying;
    private volatile boolean mBuffering;
    private volatile boolean mSuppressEndFile;
    private volatile boolean mCompleted;
    private volatile boolean mRenderingStarted;
    private volatile boolean mInitialized;

    private volatile float mSpeed = 1.0f;
    private volatile boolean mIsLooping;
    private volatile double mVolume = 1.0;

    private volatile long mDurationMs;
    private volatile long mPositionMs;
    private volatile long mCacheSpeed;
    private volatile int mBufferedPercent;
    private volatile int mVideoWidth;
    private volatile int mVideoHeight;

    private String mDataSource;
    private Map<String, String> mHeaders;

    private Surface mSurface;
    private SurfaceHolder mSurfaceHolder;
    private boolean mSurfaceAttached;
    private int mSurfaceWidth;
    private int mSurfaceHeight;

    private final MPVLib.EventObserver mEventObserver = new MPVLib.EventObserver() {
        @Override
        public void eventProperty(String name) {
        }

        @Override
        public void eventProperty(String name, long value) {
            if ("cache-buffering-state".equals(name)) {
                mBufferedPercent = (int) Math.max(0, Math.min(100, value));
            } else if ("width".equals(name)) {
                if (value > 0) updateVideoSize((int) value, mVideoHeight);
            } else if ("height".equals(name)) {
                if (value > 0) updateVideoSize(mVideoWidth, (int) value);
            } else if ("cache-speed".equals(name)) {
                mCacheSpeed = value;
            }
        }

        @Override
        public void eventProperty(String name, double value) {
            if ("time-pos".equals(name)) {
                mPositionMs = (long) (value * 1000);
            } else if ("duration".equals(name)) {
                mDurationMs = (long) (value * 1000);
            }
        }

        @Override
        public void eventProperty(String name, boolean value) {
            if ("pause".equals(name)) {
                mPlaying = !value && !mCompleted;
            } else if ("paused-for-cache".equals(name)) {
                if (value) {
                    if (!mBuffering) {
                        mBuffering = true;
                        postInfo(MEDIA_INFO_BUFFERING_START, 0);
                    }
                } else {
                    if (mBuffering) {
                        mBuffering = false;
                        postInfo(MEDIA_INFO_BUFFERING_END, 0);
                    }
                }
            }
        }

        @Override
        public void eventProperty(String name, String value) {
        }

        @Override
        public void event(int event) {
            switch (event) {
                case MPVLib.MPV_EVENT_START_FILE:
                    mPrepared = false;
                    mSuppressEndFile = false;
                    mCompleted = false;
                    mRenderingStarted = false;
                    mBuffering = false;
                    break;
                case MPVLib.MPV_EVENT_FILE_LOADED:
                    onFileLoaded();
                    break;
                case MPVLib.MPV_EVENT_VIDEO_RECONFIG:
                    Integer width = MPVLib.getPropertyInt("width");
                    Integer height = MPVLib.getPropertyInt("height");
                    if (width != null && height != null && width > 0 && height > 0) {
                        updateVideoSize(width, height);
                    }
                    break;
                case MPVLib.MPV_EVENT_PLAYBACK_RESTART:
                    if (mPrepared && !mRenderingStarted && !mCompleted) {
                        mRenderingStarted = true;
                        postInfo(MEDIA_INFO_RENDERING_START, 0);
                    }
                    break;
                case MPVLib.MPV_EVENT_END_FILE:
                    onEndFile();
                    break;
                default:
                    break;
            }
        }
    };

    private final MPVLib.LogObserver mLogObserver = new MPVLib.LogObserver() {
        @Override
        public void logMessage(String prefix, int level, String text) {
            if (level <= MPVLib.MPV_LOG_LEVEL_ERROR) {
                LOG.e("mpv:" + prefix + " " + text);
            }
        }
    };

    public MpvPlayer(Context context) {
        mAppContext = context.getApplicationContext();
    }

    private void postInfo(final int what, final int extra) {
        mMainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (!mReleased && mPlayerEventListener != null) {
                    mPlayerEventListener.onInfo(what, extra);
                }
            }
        });
    }

    private void updateVideoSize(final int width, final int height) {
        if (width <= 0 || height <= 0) return;
        if (width == mVideoWidth && height == mVideoHeight) return;
        mVideoWidth = width;
        mVideoHeight = height;
        mMainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (!mReleased && mPlayerEventListener != null) {
                    mPlayerEventListener.onVideoSizeChanged(width, height);
                }
            }
        });
    }

    private void onFileLoaded() {
        mPrepared = true;
        Double duration = MPVLib.getPropertyDouble("duration");
        if (duration != null && duration > 0) {
            mDurationMs = (long) (duration * 1000);
        }
        Integer width = MPVLib.getPropertyInt("width");
        Integer height = MPVLib.getPropertyInt("height");
        if (width != null && height != null && width > 0 && height > 0) {
            updateVideoSize(width, height);
        }
        long startPosition = getStartPosition();
        if (startPosition > 0) {
            try {
                MPVLib.setPropertyDouble("time-pos", startPosition / 1000.0);
            } catch (Throwable th) {
                th.printStackTrace();
            }
        }
        markStartPositionApplied();
        mMainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (!mReleased && mPlayerEventListener != null) {
                    mPlayerEventListener.onPrepared();
                }
            }
        });
    }

    private void onEndFile() {
        if (mReleased || mSuppressEndFile) return;
        Boolean eof = null;
        try {
            eof = MPVLib.getPropertyBoolean("eof-reached");
        } catch (Throwable th) {
            th.printStackTrace();
        }
        if (eof != null && eof) {
            if (mCompleted) return;
            mCompleted = true;
            mPlaying = false;
            mMainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (!mReleased && mPlayerEventListener != null) {
                        mPlayerEventListener.onCompletion();
                    }
                }
            });
        } else {
            mPlaying = false;
            mMainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (!mReleased && mPlayerEventListener != null) {
                        mPlayerEventListener.onError();
                    }
                }
            });
        }
    }

    @Override
    public void initPlayer() {
        synchronized (sMpvLock) {
            if (sActivePlayer != null && sActivePlayer != this) {
                sActivePlayer.releaseInternal();
            }
            sActivePlayer = this;
            try {
                MPVLib.create(mAppContext);
                MPVLib.setOptionString("config", "no");
                MPVLib.setOptionString("vo", "gpu");
                MPVLib.setOptionString("gpu-context", "android");
                MPVLib.setOptionString("hwdec", "mediacodec-copy");
                MPVLib.setOptionString("hwdec-codecs", "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1");
                MPVLib.setOptionString("ao", "audiotrack,opensles");
                MPVLib.setOptionString("keep-open", "no");
                MPVLib.setOptionString("force-window", "yes");
                MPVLib.setOptionString("user-agent", DEFAULT_USER_AGENT);
                MPVLib.setOptionString("network-timeout", "30");
                MPVLib.setOptionString("osd-level", "0");
                boolean isLive = Hawk.get(HawkConfig.PLAYER_IS_LIVE, false);
                if (isLive) {
                    MPVLib.setOptionString("cache", "no");
                    MPVLib.setOptionString("demuxer-readahead-secs", "0");
                } else {
                    MPVLib.setOptionString("cache", "auto");
                    MPVLib.setOptionString("cache-initial", "0");
                    MPVLib.setOptionString("cache-seek-min", "0");
                    MPVLib.setOptionString("demuxer-max-bytes", "64MiB");
                    MPVLib.setOptionString("demuxer-readahead-secs", "3");
                }
                MPVLib.addObserver(mEventObserver);
                MPVLib.addLogObserver(mLogObserver);
                MPVLib.init();
                mInitialized = true;
                MPVLib.observeProperty("time-pos", MPVLib.MPV_FORMAT_DOUBLE);
                MPVLib.observeProperty("duration", MPVLib.MPV_FORMAT_DOUBLE);
                MPVLib.observeProperty("pause", MPVLib.MPV_FORMAT_FLAG);
                MPVLib.observeProperty("paused-for-cache", MPVLib.MPV_FORMAT_FLAG);
                MPVLib.observeProperty("eof-reached", MPVLib.MPV_FORMAT_FLAG);
                MPVLib.observeProperty("cache-buffering-state", MPVLib.MPV_FORMAT_INT64);
                MPVLib.observeProperty("cache-speed", MPVLib.MPV_FORMAT_INT64);
                MPVLib.observeProperty("width", MPVLib.MPV_FORMAT_INT64);
                MPVLib.observeProperty("height", MPVLib.MPV_FORMAT_INT64);
                if (mSurface != null && mSurface.isValid()) {
                    attachSurface(mSurface);
                } else {
                    updateSurfaceSize();
                }
            } catch (Throwable th) {
                th.printStackTrace();
                mInitialized = false;
                final PlayerEventListener listener = mPlayerEventListener;
                if (listener != null) {
                    mMainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (!mReleased && listener == mPlayerEventListener) {
                                listener.onError();
                            }
                        }
                    });
                }
            }
        }
    }

    private void attachSurface(Surface surface) {
        if (mSurfaceAttached) {
            try {
                MPVLib.detachSurface();
            } catch (Throwable th) {
                th.printStackTrace();
            }
            mSurfaceAttached = false;
        }
        mSurface = surface;
        try {
            MPVLib.attachSurface(surface);
            mSurfaceAttached = true;
            MPVLib.setOptionString("force-window", "yes");
            MPVLib.setOptionString("vo", "gpu");
            updateSurfaceSize();
        } catch (Throwable th) {
            th.printStackTrace();
        }
    }

    private void updateSurfaceSize() {
        if (mReleased || !mInitialized || !mSurfaceAttached) return;
        if (mSurfaceWidth <= 0 || mSurfaceHeight <= 0) return;
        try {
            MPVLib.setPropertyString("android-surface-size", mSurfaceWidth + "x" + mSurfaceHeight);
        } catch (Throwable th) {
            th.printStackTrace();
        }
    }

    @Override
    public void setDataSource(String path, Map<String, String> headers) {
        if (!TextUtils.isEmpty(path) && path.startsWith("/")) {
            path = "file://" + path;
        }
        mDataSource = path;
        mHeaders = headers;
    }

    @Override
    public void setDataSource(AssetFileDescriptor fd) {
        if (!mReleased && mPlayerEventListener != null) {
            mPlayerEventListener.onError();
        }
    }

    private String buildUserAgent() {
        if (mHeaders != null) {
            for (Map.Entry<String, String> entry : mHeaders.entrySet()) {
                if (entry.getKey() != null && entry.getKey().equalsIgnoreCase("User-Agent")
                        && !TextUtils.isEmpty(entry.getValue())) {
                    return entry.getValue().trim();
                }
            }
        }
        return DEFAULT_USER_AGENT;
    }

    private String buildHeaderFields() {
        if (mHeaders == null || mHeaders.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : mHeaders.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (TextUtils.isEmpty(key) || TextUtils.isEmpty(value)) continue;
            if (ExoMediaSourceHelper.HEADER_FORMAT.equalsIgnoreCase(key)) continue;
            if ("User-Agent".equalsIgnoreCase(key)) continue;
            if (sb.length() > 0) sb.append(",");
            sb.append(key.trim()).append(": ").append(value.trim());
        }
        return sb.length() > 0 ? sb.toString() : null;
    }

    @Override
    public void prepareAsync() {
        if (mReleased || !mInitialized || TextUtils.isEmpty(mDataSource)) {
            if (!mReleased && mPlayerEventListener != null) {
                mPlayerEventListener.onError();
            }
            return;
        }
        try {
            mSuppressEndFile = false;
            mCompleted = false;
            mPrepared = false;
            mRenderingStarted = false;
            mDurationMs = 0;
            mPositionMs = 0;
            mVideoWidth = 0;
            mVideoHeight = 0;
            MPVLib.setOptionString("user-agent", buildUserAgent());
            String headerFields = buildHeaderFields();
            if (!TextUtils.isEmpty(headerFields)) {
                MPVLib.setOptionString("http-header-fields", headerFields);
            } else {
                MPVLib.setOptionString("http-header-fields", "");
            }
            List<String> options = new ArrayList<>();
            if (mIsLooping) {
                options.add("loop-file=inf");
            }
            if (options.isEmpty()) {
                MPVLib.command(new String[]{"loadfile", mDataSource, "replace"});
            } else {
                MPVLib.command(new String[]{"loadfile", mDataSource, "replace", "0", TextUtils.join(",", options)});
            }
        } catch (Throwable th) {
            th.printStackTrace();
            if (!mReleased && mPlayerEventListener != null) {
                mPlayerEventListener.onError();
            }
        }
    }

    @Override
    public void start() {
        if (mReleased || !mInitialized) return;
        try {
            MPVLib.setPropertyBoolean("pause", false);
            if (mPrepared && !mCompleted) mPlaying = true;
        } catch (Throwable th) {
            th.printStackTrace();
        }
    }

    @Override
    public void pause() {
        if (mReleased || !mInitialized) return;
        try {
            MPVLib.setPropertyBoolean("pause", true);
            mPlaying = false;
        } catch (Throwable th) {
            th.printStackTrace();
        }
    }

    @Override
    public void stop() {
        if (mReleased || !mInitialized) return;
        try {
            mSuppressEndFile = true;
            mPlaying = false;
            MPVLib.command(new String[]{"stop"});
        } catch (Throwable th) {
            th.printStackTrace();
        }
    }

    @Override
    public void reset() {
        if (mReleased || !mInitialized) return;
        try {
            mSuppressEndFile = true;
            mPlaying = false;
            mPrepared = false;
            mCompleted = false;
            mRenderingStarted = false;
            mBuffering = false;
            mDurationMs = 0;
            mPositionMs = 0;
            mVideoWidth = 0;
            mVideoHeight = 0;
            MPVLib.command(new String[]{"stop"});
        } catch (Throwable th) {
            th.printStackTrace();
        }
    }

    @Override
    public boolean keepRenderViewOnReset() {
        return true;
    }

    @Override
    public boolean isPlaying() {
        if (mReleased || !mInitialized) return false;
        try {
            Boolean paused = MPVLib.getPropertyBoolean("pause");
            if (paused != null) {
                mPlaying = !paused && !mCompleted;
            }
        } catch (Throwable ignored) {
        }
        return mPlaying && !mReleased;
    }

    @Override
    public void seekTo(long time) {
        if (mReleased || !mInitialized) return;
        try {
            MPVLib.setPropertyDouble("time-pos", Math.max(0, time) / 1000.0);
        } catch (Throwable th) {
            th.printStackTrace();
        }
    }

    @Override
    public void release() {
        synchronized (sMpvLock) {
            releaseInternal();
        }
    }

    private void releaseInternal() {
        if (mReleased) return;
        mReleased = true;
        mPlaying = false;
        try {
            if (mInitialized) {
                MPVLib.removeObserver(mEventObserver);
                MPVLib.removeLogObserver(mLogObserver);
            }
        } catch (Throwable th) {
            th.printStackTrace();
        }
        try {
            if (mSurfaceAttached) {
                MPVLib.detachSurface();
                mSurfaceAttached = false;
            }
        } catch (Throwable th) {
            th.printStackTrace();
        }
        if (mInitialized) {
            try {
                MPVLib.destroy();
            } catch (Throwable th) {
                th.printStackTrace();
            }
            mInitialized = false;
        }
        mSurface = null;
        mSurfaceHolder = null;
        if (sActivePlayer == this) {
            sActivePlayer = null;
        }
    }

    @Override
    public long getCurrentPosition() {
        if (mReleased || !mInitialized) return mPositionMs;
        try {
            Double pos = MPVLib.getPropertyDouble("time-pos");
            if (pos != null && pos >= 0) {
                mPositionMs = (long) (pos * 1000);
            }
        } catch (Throwable ignored) {
        }
        return mPositionMs;
    }

    @Override
    public long getDuration() {
        if (mReleased || !mInitialized) return mDurationMs;
        try {
            Double dur = MPVLib.getPropertyDouble("duration");
            if (dur != null && dur > 0) {
                mDurationMs = (long) (dur * 1000);
            }
        } catch (Throwable ignored) {
        }
        return mDurationMs;
    }

    @Override
    public int getBufferedPercentage() {
        return mBufferedPercent;
    }

    @Override
    public void setSurface(Surface surface) {
        if (mReleased) return;
        if (surface == mSurface) return;
        if (surface == null || !surface.isValid()) {
            if (mSurfaceAttached && mInitialized) {
                try {
                    MPVLib.detachSurface();
                } catch (Throwable th) {
                    th.printStackTrace();
                }
                mSurfaceAttached = false;
            }
            mSurface = null;
            return;
        }
        if (mInitialized) {
            attachSurface(surface);
        } else {
            mSurface = surface;
        }
    }

    @Override
    public void setDisplay(SurfaceHolder holder) {
        if (mReleased) return;
        mSurfaceHolder = holder;
        if (holder == null) {
            mSurfaceWidth = 0;
            mSurfaceHeight = 0;
            setSurface(null);
        } else {
            try {
                Rect frame = holder.getSurfaceFrame();
                if (frame != null && frame.width() > 0 && frame.height() > 0) {
                    mSurfaceWidth = frame.width();
                    mSurfaceHeight = frame.height();
                }
            } catch (Throwable th) {
                th.printStackTrace();
            }
            setSurface(holder.getSurface());
            updateSurfaceSize();
        }
    }

    @Override
    public void setVolume(float v1, float v2) {
        mVolume = Math.max(0f, Math.min(1f, Math.max(v1, v2)));
        if (mReleased || !mInitialized) return;
        try {
            MPVLib.setPropertyDouble("volume", mVolume * 100.0);
        } catch (Throwable th) {
            th.printStackTrace();
        }
    }

    @Override
    public void setLooping(boolean isLooping) {
        mIsLooping = isLooping;
        if (mReleased || !mInitialized) return;
        try {
            MPVLib.setOptionString("loop-file", isLooping ? "inf" : "no");
        } catch (Throwable th) {
            th.printStackTrace();
        }
    }

    @Override
    public void setOptions() {
        if (mReleased || !mInitialized) return;
        try {
            MPVLib.setOptionString("loop-file", mIsLooping ? "inf" : "no");
            MPVLib.setPropertyDouble("volume", mVolume * 100.0);
            MPVLib.setPropertyDouble("speed", (double) mSpeed);
        } catch (Throwable th) {
            th.printStackTrace();
        }
    }

    @Override
    public void setSpeed(float speed) {
        if (speed <= 0) return;
        mSpeed = speed;
        if (mReleased || !mInitialized) return;
        try {
            MPVLib.setPropertyDouble("speed", (double) speed);
        } catch (Throwable th) {
            th.printStackTrace();
        }
    }

    @Override
    public float getSpeed() {
        return mSpeed;
    }

    @Override
    public long getTcpSpeed() {
        return mCacheSpeed;
    }
}
