package com.github.tvbox.osc.ui.dialog;

import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.core.content.FileProvider;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.util.OkGoHelper;
import com.github.tvbox.osc.util.UpdateManager;

import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * 更新提示对话框。
 *
 * 下载支持断点续传：未完成的文件保留为 *.download，重试或切换镜像时通过
 * HTTP Range 从断点继续，避免代理不稳定时反复从头下载。
 */
public class UpdateDialog extends BaseDialog {

    private final String apkUrl;
    private final List<String> candidates;
    private final OkHttpClient client;
    private final Handler main = new Handler(Looper.getMainLooper());

    private TextView tvVersion;
    private TextView tvUpdateMsg;
    private TextView tvProgress;
    private TextView btnUpdate;
    private TextView btnLater;
    private LinearLayout llProgress;
    private ProgressBar pbDownload;

    private File apkFile;
    private File partFile;
    private Call call;
    private boolean downloading;

    public UpdateDialog(@NonNull @NotNull Context context, String versionName, String updateMsg, String apkUrl) {
        super(context);
        this.apkUrl = apkUrl == null ? "" : apkUrl.trim();
        this.candidates = UpdateManager.candidates(this.apkUrl);
        this.client = buildClient();
        setContentView(R.layout.dialog_update);
        bindViews(versionName, updateMsg);
    }

    private static OkHttpClient buildClient() {
        OkHttpClient base = OkGoHelper.getDefaultClient();
        OkHttpClient.Builder builder = base != null ? base.newBuilder() : new OkHttpClient.Builder();
        return builder.connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build();
    }

    private void bindViews(String versionName, String updateMsg) {
        tvVersion = findViewById(R.id.tvVersion);
        tvUpdateMsg = findViewById(R.id.tvUpdateMsg);
        tvProgress = findViewById(R.id.tvProgress);
        btnUpdate = findViewById(R.id.btnUpdate);
        btnLater = findViewById(R.id.btnLater);
        llProgress = findViewById(R.id.llProgress);
        pbDownload = findViewById(R.id.pbDownload);

        tvVersion.setText(versionName == null || versionName.trim().isEmpty() ? "" : "v" + trimVersion(versionName));
        tvUpdateMsg.setText(updateMsg == null || updateMsg.trim().isEmpty()
                ? "修复已知问题，提升整体稳定性。"
                : updateMsg.trim());

        btnUpdate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startDownload();
            }
        });
        btnLater.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismiss();
            }
        });
        setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dialog) {
                cancelDownload();
            }
        });
    }

    private static String trimVersion(String versionName) {
        String name = versionName.trim();
        return name.startsWith("v") || name.startsWith("V") ? name.substring(1) : name;
    }

    private void startDownload() {
        if (downloading) {
            return;
        }
        if (candidates.isEmpty()) {
            toast("下载地址无效");
            return;
        }
        apkFile = new File(UpdateManager.apkDir(getContext()), UpdateManager.fileNameOf(apkUrl));
        partFile = new File(apkFile.getParentFile(), apkFile.getName() + ".download");
        // 清理历史版本的安装包，避免外部目录不断变大
        File[] olds = apkFile.getParentFile().listFiles();
        if (olds != null) {
            for (File old : olds) {
                if (old.getName().endsWith(".apk") && !old.equals(apkFile)) {
                    //noinspection ResultOfMethodCallIgnored
                    old.delete();
                }
            }
        }
        downloading = true;
        btnUpdate.setEnabled(false);
        btnUpdate.setText("立即更新");
        llProgress.setVisibility(View.VISIBLE);
        pbDownload.setProgress(0);
        long kept = partFile.exists() ? partFile.length() : 0L;
        tvProgress.setText(kept > 0
                ? "从 " + formatSize(kept) + " 处继续下载…"
                : "正在连接下载服务器…");
        download(0);
    }

    private void download(final int index) {
        if (!downloading) {
            return;
        }
        if (index >= candidates.size()) {
            onDownloadFailed();
            return;
        }
        final String url = candidates.get(index);
        final long existing = partFile.exists() ? partFile.length() : 0L;
        Request.Builder builder = new Request.Builder().url(url).get();
        if (existing > 0) {
            builder.header("Range", "bytes=" + existing + "-");
        }
        call = client.newCall(builder.build());
        call.enqueue(new Callback() {
            @Override
            public void onFailure(Call c, IOException e) {
                if (c.isCanceled()) {
                    return;
                }
                download(index + 1);
            }

            @Override
            public void onResponse(Call c, Response response) {
                if (c.isCanceled()) {
                    response.close();
                    return;
                }
                try {
                    int code = response.code();
                    if (code == 416 && existing > 0) {
                        // 断点已超过远端文件长度，清空后从头下载
                        //noinspection ResultOfMethodCallIgnored
                        partFile.delete();
                        response.close();
                        download(index);
                        return;
                    }
                    if (code != 200 && code != 206) {
                        response.close();
                        download(index + 1);
                        return;
                    }
                    boolean append = code == 206 && existing > 0 && partFile.exists();
                    save(response, append, index);
                } catch (Throwable th) {
                    th.printStackTrace();
                    response.close();
                    download(index + 1);
                }
            }
        });
    }

    private void save(Response response, boolean append, int index) {
        long base = append ? partFile.length() : 0L;
        long length = response.body() == null ? -1L : response.body().contentLength();
        final long total = length > 0 ? base + length : -1L;

        InputStream in = null;
        FileOutputStream out = null;
        long written = 0L;
        long lastNotify = 0L;
        try {
            in = response.body() == null ? null : response.body().byteStream();
            if (in == null) {
                download(index + 1);
                return;
            }
            out = new FileOutputStream(partFile, append);
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                written += read;
                long now = System.currentTimeMillis();
                if (now - lastNotify >= 120) {
                    lastNotify = now;
                    notifyProgress(base + written, total);
                }
            }
            out.flush();
            closeQuietly(out);
            out = null;
            closeQuietly(in);
            in = null;
            notifyProgress(base + written, total);

            if (total > 0 && base + written < total) {
                // 服务端提前断开：保留已下载部分，换下一个候选续传
                download(index + 1);
                return;
            }
            onDownloaded();
        } catch (IOException e) {
            e.printStackTrace();
            // 保留 .download 半成品，下次重试时继续续传
            download(index + 1);
        } finally {
            closeQuietly(in);
            closeQuietly(out);
        }
    }

    private void notifyProgress(long current, long total) {
        final int percent = total > 0 ? (int) Math.min(100L, current * 100L / total) : -1;
        final String text = total > 0
                ? String.format(Locale.US, "%s / %s  %d%%", formatSize(current), formatSize(total), percent)
                : "已下载 " + formatSize(current);
        main.post(new Runnable() {
            @Override
            public void run() {
                if (!isShowing()) {
                    return;
                }
                if (percent >= 0) {
                    pbDownload.setProgress(percent);
                }
                tvProgress.setText(text);
            }
        });
    }

    private void onDownloaded() {
        final File target = apkFile;
        final File source = partFile;
        if (target.exists()) {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
        }
        if (!source.renameTo(target)) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    toast("安装包保存失败，请重试");
                }
            });
            onDownloadFailed();
            return;
        }
        downloading = false;
        main.post(new Runnable() {
            @Override
            public void run() {
                dismiss();
                installApk(target);
            }
        });
    }

    private void onDownloadFailed() {
        downloading = false;
        main.post(new Runnable() {
            @Override
            public void run() {
                if (!isShowing()) {
                    return;
                }
                btnUpdate.setEnabled(true);
                btnUpdate.setText("重试");
                long kept = partFile != null && partFile.exists() ? partFile.length() : 0L;
                tvProgress.setText(kept > 0
                        ? "下载失败，已保留 " + formatSize(kept) + "，点击重试可续传"
                        : "下载失败，请检查网络后重试");
            }
        });
    }

    private void cancelDownload() {
        downloading = false;
        if (call != null) {
            call.cancel();
            call = null;
        }
    }

    private void installApk(File apk) {
        Context context = getContext();
        if (apk == null || !apk.exists() || apk.length() == 0) {
            toast("安装包下载失败，请稍后重试");
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !context.getPackageManager().canRequestPackageInstalls()) {
            toast("请允许安装未知来源应用后重试");
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + context.getPackageName()));
                if (!(context instanceof Activity)) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                }
                context.startActivity(intent);
            } catch (Throwable ignored) {
                // 部分电视盒子没有该设置页
            }
            return;
        }
        try {
            Uri uri = FileProvider.getUriForFile(context,
                    context.getPackageName() + ".fileprovider", apk);
            Intent intent = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (!(context instanceof Activity)) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            context.startActivity(intent);
        } catch (Throwable th) {
            th.printStackTrace();
            toast("拉起安装失败");
        }
    }

    private static String formatSize(long bytes) {
        if (bytes <= 0) {
            return "0 MB";
        }
        double mb = bytes / 1024.0 / 1024.0;
        return String.format(Locale.US, "%.1f MB", mb);
    }

    private void toast(String msg) {
        Toast.makeText(getContext(), msg, Toast.LENGTH_SHORT).show();
    }

    private static void closeQuietly(java.io.Closeable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (IOException ignored) {
            }
        }
    }
}
