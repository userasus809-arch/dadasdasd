package org.telegram.messenger;

import android.app.Activity;
import android.content.SharedPreferences;
import android.text.TextUtils;

import org.json.JSONObject;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.web.HttpGetFileTask;
import org.telegram.ui.web.HttpGetTask;

import java.io.File;
import java.util.ArrayList;

public class BetaUpdaterController {

    private static BetaUpdaterController instance;
    public static BetaUpdaterController getInstance() {
        if (instance == null) {
            instance = new BetaUpdaterController();
        }
        return instance;
    }

    private String version;
    private int versionCode;
    private String changelog;
    private String path;
    private String fileUrl;
    private long lastCheck;
    private boolean lastCheckFailed;

    public BetaUpdaterController() {
        load();
    }

    private SharedPreferences getSharedPreferences() {
        return ApplicationLoader.applicationContext.getSharedPreferences("beta", Activity.MODE_PRIVATE);
    }

    private void load() {
        final SharedPreferences prefs = getSharedPreferences();

        version = prefs.getString("version", null);
        versionCode = prefs.getInt("versionCode", 0);
        changelog = prefs.getString("changelog", null);
        path = prefs.getString("path", null);
        fileUrl = prefs.getString("fileUrl", null);
        lastCheck = prefs.getLong("lastCheck", 0L);

        if (getCurrentVersionCode() >= versionCode || (!TextUtils.isEmpty(path) && !new File(path).exists())) {
            if (!TextUtils.isEmpty(path)) {
                try {
                    new File(path).delete();
                } catch (Exception e) {
                    FileLog.e(e);
                }
            }
            version = null;
            versionCode = 0;
            path = null;
            fileUrl = null;
            changelog = null;
            lastCheck = 0;
            save();
        }
    }

    private void save() {
        final SharedPreferences.Editor e = getSharedPreferences().edit();
        if (TextUtils.isEmpty(version)) {
            e.remove("version");
        } else {
            e.putString("version", version);
        }
        if (TextUtils.isEmpty(changelog)) {
            e.remove("changelog");
        } else {
            e.putString("changelog", changelog);
        }
        if (versionCode == 0) {
            e.remove("versionCode");
        } else {
            e.putInt("versionCode", versionCode);
        }
        if (TextUtils.isEmpty(path)) {
            e.remove("path");
        } else {
            e.putString("path", path);
        }
        if (TextUtils.isEmpty(fileUrl)) {
            e.remove("fileUrl");
        } else {
            e.putString("fileUrl", fileUrl);
        }
        if (lastCheck == 0) {
            e.remove("lastCheck");
        } else {
            e.putLong("lastCheck", lastCheck);
        }
        e.apply();
    }

    private final static long CHECK_INTERVAL_PAUSED = 1000 * 60 * 60 * 24; // 1 day
    private final static long CHECK_INTERVAL = 1000 * 60 * 20; // 20 minutes
    private final static long CHECK_INTERVAL_PRIVATE = 1000 * 60 * 4; // 4 minutes

    private boolean firstCheck = true;
    private boolean checkingForUpdate;
    private final ArrayList<Runnable> pendingCallbacks = new ArrayList<>();
    private final Runnable scheduledUpdateCheck = () -> checkForUpdate(false, null);

    public boolean isLastCheckFailed() {
        return lastCheckFailed;
    }

    public void checkForUpdate(boolean force, Runnable whenDone) {
        if (checkingForUpdate) {
            if (whenDone != null) {
                pendingCallbacks.add(whenDone);
            }
            return;
        }

        final String url = org.telegram.messenger.BuildConfig.BETA_URL;
        if (TextUtils.isEmpty(url)) {
            lastCheckFailed = false;
            if (whenDone != null) {
                whenDone.run();
            }
            return;
        }

        final boolean isManualCheck = force;

        if (firstCheck) {
            force = true;
        }
        if (!force && System.currentTimeMillis() - lastCheck < (ApplicationLoader.mainInterfacePaused ? CHECK_INTERVAL_PAUSED : (BuildVars.DEBUG_PRIVATE_VERSION ? CHECK_INTERVAL_PRIVATE : CHECK_INTERVAL))) {
            if (whenDone != null) {
                whenDone.run();
            }
            return;
        }

        checkingForUpdate = true;
        firstCheck = false;
        if (whenDone != null) {
            pendingCallbacks.add(whenDone);
        }

        if (isManualCheck && BuildVars.LOGS_ENABLED) {
            FileLog.d("BetaUpdater: Manual update check requested");
            FileLog.d("BetaUpdater: Current version: " + getCurrentVersion() + " (" + getCurrentVersionCode() + ")");
            FileLog.d("BetaUpdater: Checking URL: " + url);
        }

        new HttpGetTask(str -> AndroidUtilities.runOnUIThread(() -> {
            checkingForUpdate = false;
            final ArrayList<Runnable> callbacks = new ArrayList<>(pendingCallbacks);
            pendingCallbacks.clear();

            try {
                if (TextUtils.isEmpty(str)) {
                    throw new IllegalStateException("Empty update response");
                }
                final JSONObject json = new JSONObject(str);
                final String newVersion = json.getString("version");
                final int newVersionCode = json.getInt("version_code");
                final String remoteFileUrl = json.getString("file_url");
                final String remoteChangelog = json.optString("changelog", null);

                if (TextUtils.isEmpty(newVersion) || newVersionCode <= 0 || TextUtils.isEmpty(remoteFileUrl)) {
                    throw new IllegalArgumentException("Invalid update metadata");
                }

                if (isManualCheck && BuildVars.LOGS_ENABLED) {
                    FileLog.d("BetaUpdater: Remote version: " + newVersion + " (" + newVersionCode + ")");
                    FileLog.d("BetaUpdater: File URL: " + remoteFileUrl);
                }

                final int oldVersionCode = this.versionCode;
                final String currentVersion = getCurrentVersion();
                final int currentVersionCode = getCurrentVersionCode();

                if (
                    (version == null || (SharedConfig.versionBiggerOrEqual(newVersion, version) && newVersionCode > versionCode)) &&
                    SharedConfig.versionBiggerOrEqual(newVersion, currentVersion) && newVersionCode > currentVersionCode
                ) { // received newer version
                    deleteDownloadedFile();
                    version = newVersion;
                    versionCode = newVersionCode;
                    this.fileUrl = remoteFileUrl;
                    this.changelog = remoteChangelog;
                } else if (
                    version != null && versionCode != 0 &&
                    SharedConfig.versionBiggerOrEqual(version, newVersion) && versionCode == newVersionCode &&
                    SharedConfig.versionBiggerOrEqual(newVersion, currentVersion) && newVersionCode > currentVersionCode
                ) { // received the same pending version
                    this.fileUrl = remoteFileUrl;
                    this.changelog = remoteChangelog;
                } else { // received lower version or already up to date
                    deleteDownloadedFile();
                    if (SharedConfig.versionBiggerOrEqual(newVersion, currentVersion) && newVersionCode > currentVersionCode) {
                        // remote version is still newer than current installed, even though local cached was higher
                        version = newVersion;
                        versionCode = newVersionCode;
                        this.fileUrl = remoteFileUrl;
                        this.changelog = remoteChangelog;
                    } else {
                        // remote version is the same or older than current installed
                        version = null;
                        versionCode = 0;
                        this.fileUrl = null;
                        this.changelog = null;
                    }
                }

                this.lastCheck = System.currentTimeMillis();
                this.lastCheckFailed = false;
                save();

                final boolean hasNewUpdate = this.versionCode != oldVersionCode;

                if (hasNewUpdate) {
                    NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.appUpdateAvailable);
                }

                scheduleNextCheck();

                if (!callbacks.isEmpty()) {
                    for (Runnable callback : callbacks) {
                        callback.run();
                    }
                } else if (hasNewUpdate && !ApplicationLoader.mainInterfacePaused) {
                    final Activity activity = LaunchActivity.instance;
                    final BetaUpdate pendingUpdate = getUpdate();
                    if (activity != null && !activity.isFinishing() && pendingUpdate != null) {
                        ApplicationLoader.applicationLoaderInstance.showCustomUpdateAppPopup(activity, pendingUpdate, UserConfig.selectedAccount);
                    }
                }
            } catch (Exception e) {
                this.lastCheckFailed = true;
                FileLog.e("BetaUpdater: Failed to check for update at " + url, e);
                if (BuildVars.LOGS_ENABLED) {
                    FileLog.e("BetaUpdater: Response received: " + str);
                }
                scheduleNextCheck();
                for (Runnable callback : callbacks) {
                    callback.run();
                }
            }
        })).execute(url);
    }

    private void scheduleNextCheck() {
        AndroidUtilities.cancelRunOnUIThread(this.scheduledUpdateCheck);
        AndroidUtilities.runOnUIThread(this.scheduledUpdateCheck, BuildVars.DEBUG_PRIVATE_VERSION ? CHECK_INTERVAL_PRIVATE : CHECK_INTERVAL);
    }

    private void deleteDownloadedFile() {
        if (!TextUtils.isEmpty(path)) {
            final File file = new File(path);
            try {
                file.delete();
            } catch (Exception e) {
                FileLog.e(e);
            }
            path = null;
        }
    }

    public BetaUpdate getUpdate() {
        if (version == null || versionCode == 0) {
            return null;
        }
        return new BetaUpdate(version, versionCode, changelog);
    }

    private boolean downloading;
    private float downloadingProgress;
    private HttpGetFileTask downloadingTask;

    public void downloadUpdate() {
        downloadUpdate(false);
    }

    private void downloadUpdate(boolean triedGettingFileUrl) {
        if (downloading || !TextUtils.isEmpty(path)) return;

        if (TextUtils.isEmpty(fileUrl)) {
            if (!triedGettingFileUrl) {
                downloading = true;
                downloadingProgress = 0.0f;
                NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.appUpdateLoading);
                checkForUpdate(true, () -> {
                    if (!downloading) return;
                    downloading = false;
                    downloadUpdate(true);
                });
            } else {
                downloading = false;
                NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.appUpdateAvailable);
            }
            return;
        }

        downloading = true;
        downloadingProgress = 0.0f;
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.appUpdateLoading);

        final HttpGetFileTask[] taskRef = new HttpGetFileTask[1];
        taskRef[0] = downloadingTask = new HttpGetFileTask(
            downloadedFile -> AndroidUtilities.runOnUIThread(() -> {
                if (downloadingTask != taskRef[0]) {
                    if (downloadedFile != null) {
                        try {
                            downloadedFile.delete();
                        } catch (Exception e) {
                            FileLog.e(e);
                        }
                    }
                    return;
                }
                downloadingTask = null;
                if (downloadedFile != null) {
                    deleteDownloadedFile();
                    path = downloadedFile.getAbsolutePath();
                    save();
                    downloadingProgress = 1.0f;
                    downloading = false;
                    NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.appUpdateAvailable);
                } else {
                    downloading = false;
                    NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.appUpdateAvailable);
                }
            }),
            progress -> {
                if (downloadingTask != taskRef[0]) return;
                downloadingProgress = progress;
                NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.appUpdateLoading);
            }
        ).setOverrideExtension("apk");
        downloadingTask.execute(fileUrl);
    }

    public void cancelDownloadingUpdate() {
        if (!downloading) return;
        if (downloadingTask != null) {
            downloadingTask.cancel(false);
            downloadingTask = null;
        }
        downloading = false;
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.appUpdateAvailable);
    }

    public boolean isDownloading() {
        return downloading;
    }

    public float getDownloadingProgress() {
        return downloadingProgress;
    }

    public File getDownloadedFile() {
        if (path == null)
            return null;
        final File file = new File(path);
        if (!file.exists()) {
            path = null;
            save();
            return null;
        }
        return file;
    }

    private String getCurrentVersion() {
        try {
            return ApplicationLoader.applicationContext.getPackageManager().getPackageInfo(ApplicationLoader.applicationContext.getPackageName(), 0).versionName;
        } catch (Exception e) {
            FileLog.e(e);
            return "";
        }
    }

    private int getCurrentVersionCode() {
        try {
            return ApplicationLoader.applicationContext.getPackageManager().getPackageInfo(ApplicationLoader.applicationContext.getPackageName(), 0).versionCode / 10;
        } catch (Exception e) {
            FileLog.e(e);
            return 0;
        }
    }

}
