package com.github.tvbox.osc.util;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.View;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import com.github.tvbox.osc.R;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.callback.FileCallback;
import com.lzy.okgo.model.Progress;
import com.lzy.okgo.model.Response;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 版本更新检测：读取远程 version.json 对比本地版本，并支持 GitHub 代理加速下载。
 *
 * 国内直连 raw.githubusercontent.com / github.com/releases 经常超时，
 * 因此所有 GitHub 地址都会展开成「加速前缀 + 原地址」的候选列表，
 * 逐个尝试，全部失败才判定为网络错误。
 */
public class UpdateManager {

    private static final String REPO_OWNER = "lushunming";
    private static final String REPO_NAME = "TVBoxOS";
    private static final String REPO_BRANCH = "main";

    /** 版本信息文件（仓库根目录 version.json） */
    private static final String VERSION_URL = "https://raw.githubusercontent.com/"
            + REPO_OWNER + "/" + REPO_NAME + "/" + REPO_BRANCH + "/version.json";

    /**
     * GitHub 加速前缀，按顺序尝试；空串表示直连。
     * 这些是公共反代，可能失效，失效时会自动落到下一个候选，不影响直连兜底。
     */
    private static final String[] GITHUB_PROXIES = {
            "https://ghfast.top/",
            "https://gh-proxy.com/",
            "https://ghproxy.net/",
            "https://gh-proxy.org/"
    };

    public static void checkUpdate(final Context context, final boolean manual) {
        checkUpdate(context, manual, 0);
    }

    private static void checkUpdate(final Context context, final boolean manual, final int index) {
        final List<String> urls = candidates(VERSION_URL);
        if (index >= urls.size()) {
            if (manual) {
                toast(context, "检测更新失败，请检查网络");
            }
            return;
        }
        OkGo.<String>get(urls.get(index))
                .execute(new AbsCallback<String>() {
                    @Override
                    public void onSuccess(Response<String> response) {
                        if (handleVersion(context, manual, response.body())) {
                            return;
                        }
                        // 内容异常（比如代理返回了错误页）时继续尝试下一个候选
                        checkUpdate(context, manual, index + 1);
                    }

                    @Override
                    public void onError(Response<String> response) {
                        super.onError(response);
                        checkUpdate(context, manual, index + 1);
                    }

                    @Override
                    public String convertResponse(okhttp3.Response response) throws Throwable {
                        return response.body().string();
                    }
                });
    }

    /**
     * 解析 version.json。
     *
     * @return true 表示已成功处理（包括“已是最新版本”），false 表示内容不可用，需要换下一个候选地址
     */
    private static boolean handleVersion(Context context, boolean manual, String body) {
        if (body == null || body.trim().isEmpty()) {
            return false;
        }
        try {
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            int serverCode = json.get("versionCode").getAsInt();
            String versionName = json.get("versionName").getAsString();
            String updateMsg = json.has("updateMsg") ? json.get("updateMsg").getAsString() : "";
            String apkUrl = json.get("apkUrl").getAsString();
            int localCode = DefaultConfig.getAppVersionCode(context);
            if (serverCode > localCode) {
                showUpdateDialog(context, versionName, updateMsg, apkUrl);
            } else if (manual) {
                toast(context, "已是最新版本");
            }
            return true;
        } catch (Throwable th) {
            th.printStackTrace();
            return false;
        }
    }

    private static void showUpdateDialog(final Context context, final String versionName,
                                         final String updateMsg, final String apkUrl) {
        final AlertDialog dialog = new AlertDialog.Builder(context, R.style.CustomDialogStyle)
                .setTitle("发现新版本 " + versionName)
                .setMessage(updateMsg == null || updateMsg.isEmpty() ? "是否立即更新？" : updateMsg)
                .setPositiveButton("立即更新", null)
                .setNegativeButton("稍后", null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.setMessage("正在连接下载服务器…");
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
                download(context, apkUrl, dialog, 0);
            }
        });
    }

    private static void download(final Context context, final String apkUrl,
                                 final AlertDialog dialog, final int index) {
        final List<String> urls = candidates(apkUrl);
        if (index >= urls.size()) {
            if (dialog != null && dialog.isShowing()) {
                dialog.setMessage("下载失败，请稍后重试");
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
            }
            return;
        }
        File dir = apkDir(context);
        OkGo.<File>get(urls.get(index))
                .execute(new FileCallback(dir.getAbsolutePath(), fileNameOf(apkUrl)) {
                    @Override
                    public void onSuccess(Response<File> response) {
                        if (dialog != null && dialog.isShowing()) {
                            dialog.dismiss();
                        }
                        installApk(context, response.body());
                    }

                    @Override
                    public void onError(Response<File> response) {
                        super.onError(response);
                        download(context, apkUrl, dialog, index + 1);
                    }

                    @Override
                    public void downloadProgress(Progress progress) {
                        if (dialog != null && dialog.isShowing()) {
                            long total = progress.totalSize;
                            int percent = total > 0 ? (int) (progress.currentSize * 100 / total) : 0;
                            dialog.setMessage("正在下载 " + percent + "%");
                        }
                    }
                });
    }

    private static void installApk(Context context, File apk) {
        if (apk == null || !apk.exists() || apk.length() == 0) {
            toast(context, "安装包下载失败，请稍后重试");
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !context.getPackageManager().canRequestPackageInstalls()) {
            toast(context, "请允许安装未知来源应用后重试");
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + context.getPackageName()));
                if (!(context instanceof Activity)) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                }
                context.startActivity(intent);
            } catch (Throwable ignored) {
                // 部分电视盒子没有该设置页，忽略即可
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
            toast(context, "拉起安装失败");
        }
    }

    /**
     * 把 GitHub 地址展开成候选列表：加速前缀 + 原地址，最后保留直连。
     * 非 GitHub 地址（例如自建服务器）原样返回，不加代理。
     */
    private static List<String> candidates(String url) {
        List<String> list = new ArrayList<>();
        if (url == null || url.trim().isEmpty()) {
            return list;
        }
        String target = url.trim();
        if (!isGithubUrl(target)) {
            list.add(target);
            return list;
        }
        for (String proxy : GITHUB_PROXIES) {
            list.add(proxy.isEmpty() ? target : proxy + target);
        }
        return list;
    }

    private static boolean isGithubUrl(String url) {
        return url.startsWith("https://github.com/")
                || url.startsWith("https://raw.githubusercontent.com/")
                || url.startsWith("https://objects.githubusercontent.com/")
                || url.startsWith("https://codeload.github.com/");
    }

    private static File apkDir(Context context) {
        File dir = context.getExternalFilesDir("apk");
        if (dir == null) {
            dir = new File(context.getCacheDir(), "apk");
        }
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    private static String fileNameOf(String url) {
        String name = url == null ? "" : url.trim();
        int slash = name.lastIndexOf('/');
        if (slash >= 0 && slash + 1 < name.length()) {
            name = name.substring(slash + 1);
        }
        int query = name.indexOf('?');
        if (query >= 0) {
            name = name.substring(0, query);
        }
        if (!name.toLowerCase().endsWith(".apk")) {
            name = "TVBox-update.apk";
        }
        return name;
    }

    private static void toast(Context context, String msg) {
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show();
    }
}
