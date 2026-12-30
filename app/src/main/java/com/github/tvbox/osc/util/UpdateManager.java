package com.github.tvbox.osc.util;

import android.content.Context;
import android.widget.Toast;

import com.github.tvbox.osc.ui.dialog.UpdateDialog;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.Response;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 版本更新检测：读取远程 version.json 对比本地版本，并支持 GitHub 代理加速。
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
            "https://v4.gh-proxy.org/",
            "https://ghfast.top/",
            "https://gh-proxy.com/",
            "https://ghproxy.net/",
            ""
    };

    /** 避免自动检测与手动检测同时弹出多个更新框 */
    private static UpdateDialog showingDialog;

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
                toast(context, "当前已是最新版本 v" + DefaultConfig.getAppVersionName(context));
            }
            return true;
        } catch (Throwable th) {
            th.printStackTrace();
            return false;
        }
    }

    private static void showUpdateDialog(Context context, String versionName, String updateMsg, String apkUrl) {
        if (showingDialog != null && showingDialog.isShowing()) {
            return;
        }
        UpdateDialog dialog = new UpdateDialog(context, versionName, updateMsg, apkUrl);
        showingDialog = dialog;
        dialog.show();
    }

    /**
     * 把 GitHub 地址展开成候选列表：加速前缀 + 原地址，最后保留直连。
     * 非 GitHub 地址（例如自建服务器）原样返回，不加代理。
     */
    public static List<String> candidates(String url) {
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

    /** 更新包目录，位于外部私有目录，FileProvider 已覆盖 Android/data 路径 */
    public static File apkDir(Context context) {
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

    /** 从下载地址推断 apk 文件名，非 apk 时给一个固定名 */
    public static String fileNameOf(String url) {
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
