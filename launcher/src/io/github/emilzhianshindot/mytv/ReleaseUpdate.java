package io.github.emilzhianshindot.mytv;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;

final class ReleaseUpdate {
    private static final String REPO = "emilzhianshin-dot/tv-home";
    static final String FILE = "my-tv.apk";
    private static final long APK_LIMIT = 25L * 1024 * 1024;
    private static final String HASH = "downloaded_apk_sha256";
    final String tag, notes;
    final int code;
    private final String url, sha;
    private final long size;

    static final class InvalidUpdate extends IOException {
        InvalidUpdate(String message) { super(message); }
    }

    private ReleaseUpdate(String tag, String notes, int code, String url, String sha, long size) {
        this.tag = tag;
        this.notes = notes;
        this.code = code;
        this.url = url;
        this.sha = sha;
        this.size = size;
    }

    static File apk(Context context) { return new File(context.getFilesDir(), FILE); }

    static ReleaseUpdate latest(Context context) throws Exception {
        HttpURLConnection connection = connect(new URL("https://api.github.com/repos/" + REPO + "/releases?per_page=30"));
        try {
            if (connection.getResponseCode() == 404) throw new InvalidUpdate("В GitHub Releases пока нет опубликованного выпуска.");
            if (connection.getResponseCode() != 200) throw new IOException("GitHub HTTP " + connection.getResponseCode());
            JSONArray releases;
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int n;
                while ((n = input.read(buffer)) != -1) {
                    if (bytes.size() + n > 1024 * 1024) throw new IOException("Release metadata too large");
                    bytes.write(buffer, 0, n);
                }
                releases = new JSONArray(bytes.toString("UTF-8"));
            }
            JSONObject release = null;
            int code = 0;
            for (int i = 0; i < releases.length(); i++) {
                JSONObject candidate = releases.getJSONObject(i);
                String tag = candidate.optString("tag_name");
                if (candidate.optBoolean("draft") || candidate.optBoolean("prerelease")
                        || !tag.matches("mytv-[1-9][0-9]{0,8}")) continue;
                int version = Integer.parseInt(tag.substring("mytv-".length()));
                if (version > code) {
                    release = candidate;
                    code = version;
                }
            }
            if (release == null) throw new InvalidUpdate("В GitHub Releases пока нет выпуска «Мой ТВ».");
            String tag = release.getString("tag_name");
            JSONArray assets = release.getJSONArray("assets");
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.getJSONObject(i);
                if (!FILE.equals(asset.optString("name"))) continue;
                String digest = asset.optString("digest");
                long size = asset.optLong("size");
                String expected = "https://github.com/" + REPO + "/releases/download/" + tag + "/" + FILE;
                if (!digest.matches("sha256:[0-9a-f]{64}") || size <= 0 || size > APK_LIMIT
                        || !expected.equals(asset.optString("browser_download_url"))) {
                    throw new InvalidUpdate("У APK нет корректных данных для проверки SHA‑256.");
                }
                LauncherSettings.preferences(context).edit().putString("latest_tag", tag).apply();
                return new ReleaseUpdate(tag, release.optString("body", ""), code, expected, digest.substring(7), size);
            }
            throw new InvalidUpdate("В последнем выпуске нет универсального APK.");
        } finally {
            connection.disconnect();
        }
    }

    void download(Context context) throws Exception {
        File temp = File.createTempFile("update-", ".apk", context.getFilesDir());
        try {
            HttpURLConnection connection = downloadConnection(new URL(url));
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            try (InputStream input = connection.getInputStream(); FileOutputStream output = new FileOutputStream(temp)) {
                byte[] buffer = new byte[32768];
                long total = 0;
                int n;
                while ((n = input.read(buffer)) != -1) {
                    total += n;
                    if (total > size) throw new InvalidUpdate("Размер APK не совпадает с выпуском.");
                    hash.update(buffer, 0, n);
                    output.write(buffer, 0, n);
                }
                if (total != size || !sha.equals(hex(hash.digest()))) {
                    throw new InvalidUpdate("Проверка SHA‑256 не пройдена.");
                }
                output.getFD().sync();
            } finally {
                connection.disconnect();
            }
            verifyPackage(context, temp, code);
            synchronized (ReleaseUpdate.class) {
                if (!temp.renameTo(apk(context))) throw new IOException("Cannot store APK");
                if (!LauncherSettings.preferences(context).edit().putString(HASH, sha).commit()) {
                    throw new IOException("Cannot store digest");
                }
            }
        } finally {
            temp.delete();
        }
    }

    private static HttpURLConnection connect(URL url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(12000);
        connection.setReadTimeout(15000);
        connection.setRequestProperty("User-Agent", "TVHome-Update");
        return connection;
    }

    private static HttpURLConnection downloadConnection(URL url) throws IOException {
        for (int i = 0; i < 4; i++) {
            String host = url.getHost();
            if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null
                    || (url.getPort() != -1 && url.getPort() != 443)
                    || !("github.com".equals(host) || host.endsWith(".githubusercontent.com"))) {
                throw new InvalidUpdate("Недопустимый адрес загрузки APK.");
            }
            HttpURLConnection connection = connect(url);
            boolean ready = false;
            try {
                int status = connection.getResponseCode();
                if (status == 200) {
                    ready = true;
                    return connection;
                }
                String location = connection.getHeaderField("Location");
                if (!(status == 301 || status == 302 || status == 303 || status == 307 || status == 308)
                        || location == null) throw new IOException("Asset HTTP " + status);
                url = new URL(url, location);
            } finally {
                if (!ready) connection.disconnect();
            }
        }
        throw new IOException("Too many redirects");
    }

    static PackageInfo current(Context context) {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), signatureFlags());
        } catch (PackageManager.NameNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int signatureFlags() {
        return Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
    }

    private static Signature[] signers(PackageInfo info) {
        if (Build.VERSION.SDK_INT >= 28) {
            return info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners();
        }
        return info.signatures;
    }

    private static void verifyPackage(Context context, File apk, int code) throws InvalidUpdate {
        PackageInfo installed = current(context);
        PackageInfo candidate = context.getPackageManager().getPackageArchiveInfo(apk.getPath(), signatureFlags());
        if (candidate == null || !installed.packageName.equals(candidate.packageName)) {
            throw new InvalidUpdate("Пакет обновления повреждён или имеет другое имя.");
        }
        if (candidate.versionCode <= installed.versionCode || (code > 0 && candidate.versionCode != code)) {
            throw new InvalidUpdate("Версия APK не соответствует обновлению или уже установлена.");
        }
        Signature[] expected = signers(installed);
        Signature[] actual = signers(candidate);
        if (expected == null || actual == null || expected.length == 0
                || !new HashSet<>(Arrays.asList(expected)).equals(new HashSet<>(Arrays.asList(actual)))) {
            throw new InvalidUpdate("Подпись APK отличается от установленного лаунчера.");
        }
    }

    static synchronized void verifyStaged(Context context) throws InvalidUpdate {
        File apk = apk(context);
        try (FileInputStream input = new FileInputStream(apk)) {
            if (apk.length() > APK_LIMIT) throw new IOException();
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[32768];
            int n;
            while ((n = input.read(buffer)) != -1) digest.update(buffer, 0, n);
            if (!hex(digest.digest()).equals(LauncherSettings.preferences(context).getString(HASH, ""))) {
                throw new IOException();
            }
        } catch (Exception e) {
            throw new InvalidUpdate("Скачанный APK не прошёл проверку. Загрузите его снова.");
        }
        verifyPackage(context, apk, 0);
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(2 * bytes.length);
        for (byte value : bytes) {
            out.append(Character.forDigit((value & 0xF0) >>> 4, 16));
            out.append(Character.forDigit(value & 0xF, 16));
        }
        return out.toString();
    }
}
