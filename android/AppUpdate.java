package local.phonemic;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;
import android.widget.Button;
import java.io.*;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Base64;

final class AppUpdate {
    private enum Stage { IDLE, CHECKING, CONFIRM, DOWNLOADING, DOWNLOAD_ERROR, LAUNCHING, INSTALLING }

    private static WeakReference<AppUpdate> current=new WeakReference<>(null);
    private final MainActivity owner;
    private final MicPanel panel;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Runnable auto=() -> check(false);

    private Stage stage=Stage.IDLE;
    private Release available;
    private String availableBase;
    private File cachedApk;
    private boolean foreground,dismissed,statusWarning,verifyingDownload,retryDownloadOnError;
    private String statusMessage="",errorTitle="",errorDetail="",errorAction="重试下载";
    private long downloadedBytes,totalBytes,opId;
    private int attemptNum=1,maxAttempts=Release.MAX_ATTEMPTS;
    private Release.CancelHandle activeCancel;
    private long due=SystemClock.elapsedRealtime()+5000;
    private int installing=-1;
    private final Runnable timeout=() -> {
        if (installing>=0 && foreground) failInstall();
    };

    AppUpdate(MainActivity activity,Button control) {
        owner=activity;
        panel=activity.panel;
        control.setOnClickListener(v -> {
            if (!idle() || installing() || stage==Stage.CHECKING || stage==Stage.DOWNLOADING) return;
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            if (available!=null && dismissed) {
                dismissed=false;
                stage=Stage.CONFIRM;
                render();
            } else {
                check(true);
            }
        });
        panel.updatePrimary.setOnClickListener(v -> {
            if (!idle() || installing()) return;
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            if (stage==Stage.CONFIRM && available!=null) {
                startDownloadOrInstall();
            } else if (stage==Stage.DOWNLOAD_ERROR) {
                if (retryDownloadOnError && available!=null) {
                    startDownloadOrInstall();
                } else {
                    available=null;
                    availableBase=null;
                    cachedApk=null;
                    stage=Stage.IDLE;
                    check(true);
                }
            }
        });
        panel.updateSecondary.setOnClickListener(v -> {
            if (!idle() || installing>=0) return;
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            if (stage==Stage.DOWNLOADING) {
                cancelDownload();
            } else if (stage==Stage.CONFIRM || stage==Stage.DOWNLOAD_ERROR) {
                dismissed=available!=null;
                stage=Stage.IDLE;
                statusMessage="";
                statusWarning=false;
                render();
            }
        });
    }

    boolean idle() { return foreground && owner.updateIdle(); }
    boolean installing() { return installing>=0 || stage==Stage.LAUNCHING; }

    void foreground(boolean active) {
        foreground=active;
        if (active) current=new WeakReference<>(this);
        main.removeCallbacks(timeout);
        if (active && installing>=0) main.postDelayed(timeout,30000);
        render();
    }

    void render() {
        main.removeCallbacks(auto);
        boolean show=idle();
        if (!show) {
            panel.setUpdateUi(MicLayout.UpdateUi.DEFAULT,false,false);
            return;
        }
        MicLayout.UpdateUi ui;
        boolean enabled=true;
        switch (stage) {
            case INSTALLING:
                ui=MicLayout.UpdateUi.dock("等待系统确认更新",false,false,true);
                enabled=false;
                break;
            case CHECKING:
                ui=MicLayout.UpdateUi.dock("正在检查更新…",false,false,true);
                enabled=false;
                break;
            case CONFIRM:
                ui=available!=null
                    ?MicLayout.UpdateUi.confirm(available.version,available.size,cachedApk!=null && cachedApk.isFile())
                    :MicLayout.UpdateUi.DEFAULT;
                break;
            case DOWNLOADING: {
                String ver=available!=null?available.version:"";
                String hint=verifyingDownload
                    ?"正在校验签名、证书与哈希…"
                    :(attemptNum>1?("网络波动，正在第 "+attemptNum+"/"+maxAttempts+" 次尝试…"):"校验签名与证书后拉起安装");
                ui=MicLayout.UpdateUi.downloading(ver,downloadedBytes,totalBytes,hint,verifyingDownload);
                enabled=false;
                break;
            }
            case LAUNCHING:
                ui=MicLayout.UpdateUi.launching(available!=null?available.version:"");
                enabled=false;
                break;
            case DOWNLOAD_ERROR:
                ui=MicLayout.UpdateUi.downloadError(
                    available!=null?available.version:"",errorTitle,errorDetail,errorAction);
                break;
            default:
                if (available!=null && dismissed) {
                    ui=MicLayout.UpdateUi.dock("最新版 "+available.version,true,false,false);
                } else if (!statusMessage.isEmpty()) {
                    ui=MicLayout.UpdateUi.dock(statusMessage,false,statusWarning,false);
                } else {
                    ui=MicLayout.UpdateUi.DEFAULT;
                }
                if (available==null) {
                    main.postDelayed(auto,Math.max(1000,due-SystemClock.elapsedRealtime()));
                }
                break;
        }
        panel.setUpdateUi(ui,true,enabled);
    }

    /** Step 1: Check manifest ONLY (never download APK during check). */
    private void check(boolean manual) {
        if (!idle() || installing() || stage==Stage.CHECKING || stage==Stage.DOWNLOADING) return;
        if (activeCancel!=null) activeCancel.cancel();
        final long myOp=++opId;
        final Release.CancelHandle cancel=new Release.CancelHandle();
        activeCancel=cancel;
        stage=Stage.CHECKING;
        statusMessage="";
        statusWarning=false;
        due=SystemClock.elapsedRealtime()+12*60*60*1000L;
        render();

        new Thread(() -> {
            try {
                String tag=Release.resolveLatestTag(cancel);
                String base=Release.base(tag,false,false);
                byte[] key;
                try (InputStream in=owner.getAssets().open("update-public.txt")) {
                    key=Base64.getDecoder().decode(new String(Release.read(in,1024),StandardCharsets.US_ASCII).trim());
                }
                byte[] manifest=Release.fetchManifest(base+Release.RECORD,cancel);
                Release release=new Release(manifest,tag,key);
                PackageInfo mine=owner.getPackageManager().getPackageInfo(Release.ID,0);
                if (!release.newer(code(mine),mine.versionName)) {
                    final String verified=release.statusFor(code(mine),mine.versionName);
                    main.post(() -> {
                        if (myOp!=opId) return;
                        available=null;
                        availableBase=null;
                        cachedApk=null;
                        dismissed=false;
                        stage=Stage.IDLE;
                        statusMessage=manual?verified:"";
                        statusWarning=false;
                        render();
                    });
                    return;
                }
                File cacheFile=cacheFileFor(release);
                File validCache=null;
                if (cacheFile.isFile()) {
                    try {
                        verifyPackage(release,cacheFile);
                        validCache=cacheFile;
                    } catch (Exception badCache) {
                        cacheFile.delete();
                    }
                }
                final File readyCache=validCache;
                main.post(() -> {
                    if (myOp!=opId) return;
                    available=release;
                    availableBase=base;
                    cachedApk=readyCache;
                    dismissed=false;
                    stage=Stage.CONFIRM;
                    statusMessage="";
                    statusWarning=false;
                    render();
                });
            } catch (Release.CancelledException ignored) {
                main.post(() -> {
                    if (myOp!=opId) return;
                    stage=Stage.IDLE;
                    render();
                });
            } catch (FileNotFoundException e) {
                finishCheckError(myOp,manual?"暂无正式版":"",false);
            } catch (Release.RateLimitException e) {
                finishCheckError(myOp,manual?"GitHub 限流，请稍后再试":"",manual);
            } catch (SecurityException|GeneralSecurityException e) {
                finishCheckError(myOp,manual?"更新校验失败":"",manual);
            } catch (Exception e) {
                finishCheckError(myOp,manual?"检查失败，点此重试":"",manual);
            }
        },"PhoneMic-update-check").start();
    }

    private void finishCheckError(long myOp,String msg,boolean warning) {
        main.post(() -> {
            if (myOp!=opId) return;
            stage=Stage.IDLE;
            statusMessage=msg;
            statusWarning=warning;
            render();
        });
    }

    /** Step 3: User explicitly confirmed "立即更新" -> reuse verified cache or download with live progress. */
    private void startDownloadOrInstall() {
        final Release release=available;
        final String base=availableBase;
        if (release==null || base==null || installing()) return;
        if (activeCancel!=null) activeCancel.cancel();
        final long myOp=++opId;
        final Release.CancelHandle cancel=new Release.CancelHandle();
        activeCancel=cancel;

        final File cacheFile=cacheFileFor(release);
        if (cachedApk!=null && cachedApk.equals(cacheFile) && cacheFile.isFile()) {
            stage=Stage.DOWNLOADING;
            downloadedBytes=release.size;
            totalBytes=release.size;
            attemptNum=1;
            verifyingDownload=true;
            render();
            new Thread(() -> {
                try {
                    verifyPackage(release,cacheFile);
                    main.post(() -> {
                        if (myOp!=opId) return;
                        cachedApk=cacheFile;
                        stage=Stage.LAUNCHING;
                        render();
                        main.post(() -> {
                            if (myOp!=opId) return;
                            proceedToInstall();
                        });
                    });
                } catch (Exception staleCache) {
                    cacheFile.delete();
                    main.post(() -> {
                        if (myOp!=opId) return;
                        cachedApk=null;
                        beginNetworkDownload(release,base,myOp,cancel);
                    });
                }
            },"PhoneMic-update-cache").start();
            return;
        }
        beginNetworkDownload(release,base,myOp,cancel);
    }

    private void beginNetworkDownload(Release release,String base,long myOp,Release.CancelHandle cancel) {
        stage=Stage.DOWNLOADING;
        downloadedBytes=0;
        totalBytes=release.size;
        attemptNum=1;
        maxAttempts=Release.MAX_ATTEMPTS;
        verifyingDownload=false;
        render();

        new Thread(() -> {
            File temp=null;
            try {
                temp=File.createTempFile("phone-update-",".apk",owner.getCacheDir());
                Release.downloadFile(base+Release.APK,release.size,temp,cancel,(dl,tot,att,max) -> main.post(() -> {
                    if (myOp!=opId || stage!=Stage.DOWNLOADING) return;
                    downloadedBytes=dl;
                    totalBytes=tot;
                    attemptNum=att;
                    maxAttempts=max;
                    render();
                }));
                if (cancel.cancelled()) throw new Release.CancelledException();
                main.post(() -> {
                    if (myOp!=opId || stage!=Stage.DOWNLOADING) return;
                    downloadedBytes=release.size;
                    totalBytes=release.size;
                    verifyingDownload=true;
                    render();
                });
                verifyPackage(release,temp);
                File finalFile=cacheFileFor(release);
                purgeOldCaches(finalFile.getName());
                if (finalFile.exists()) finalFile.delete();
                if (!temp.renameTo(finalFile)) throw new IOException("缓存保存失败");
                temp=null;
                main.post(() -> {
                    if (myOp!=opId) return;
                    cachedApk=finalFile;
                    verifyingDownload=false;
                    stage=Stage.LAUNCHING;
                    render();
                    main.post(() -> {
                        if (myOp!=opId) return;
                        proceedToInstall();
                    });
                });
            } catch (Release.CancelledException ignored) {
                if (temp!=null) temp.delete();
            } catch (Release.RateLimitException e) {
                if (temp!=null) temp.delete();
                finishDownloadError(myOp,"GitHub 限流，请稍后再试","请求过于频繁，请稍后再点重试","重试下载",true);
            } catch (SecurityException|GeneralSecurityException e) {
                if (temp!=null) temp.delete();
                File cf=cacheFileFor(release);
                if (cf.exists()) cf.delete();
                finishDownloadError(myOp,"更新校验失败","签名、证书或哈希校验未通过，未执行安装","重新检查",false);
            } catch (Exception e) {
                if (temp!=null) temp.delete();
                if (cancel.cancelled()) return;
                finishDownloadError(myOp,"下载失败，点此重试","网络中断或超时，已清理残缺临时文件","重试下载",true);
            }
        },"PhoneMic-update-download").start();
    }

    private void finishDownloadError(long myOp,String title,String detail,String action,boolean retryDownload) {
        main.post(() -> {
            if (myOp!=opId) return;
            verifyingDownload=false;
            if (!retryDownload) cachedApk=null;
            errorTitle=title;
            errorDetail=detail;
            errorAction=action;
            retryDownloadOnError=retryDownload;
            stage=Stage.DOWNLOAD_ERROR;
            render();
        });
    }

    private void cancelDownload() {
        opId++;
        if (activeCancel!=null) {
            activeCancel.cancel();
            activeCancel=null;
        }
        verifyingDownload=false;
        dismissed=available!=null;
        stage=Stage.IDLE;
        statusMessage="";
        statusWarning=false;
        render();
    }

    private File cacheFileFor(Release release) {
        return new File(owner.getCacheDir(),"update-"+release.hash+".apk");
    }

    private void purgeOldCaches(String keepName) {
        File[] files=owner.getCacheDir().listFiles();
        if (files==null) return;
        for (File f:files) {
            String n=f.getName();
            if (n.startsWith("update-") && n.endsWith(".apk") && !n.equals(keepName)) f.delete();
        }
    }

    private static long code(PackageInfo info) {
        return Build.VERSION.SDK_INT>=28?info.getLongVersionCode():info.versionCode;
    }

    private static Signature[] signers(PackageInfo info) {
        if (Build.VERSION.SDK_INT>=28) {
            Release.require(info.signingInfo!=null);
            return info.signingInfo.getApkContentsSigners();
        }
        return info.signatures;
    }

    private void verifyPackage(Release release,File file) throws Exception {
        release.verify(file);
        PackageManager pm=owner.getPackageManager();
        int flags=Build.VERSION.SDK_INT>=28?PackageManager.GET_SIGNING_CERTIFICATES:PackageManager.GET_SIGNATURES;
        PackageInfo installed=pm.getPackageInfo(Release.ID,flags);
        PackageInfo archive=pm.getPackageArchiveInfo(file.getAbsolutePath(),flags);
        Release.require(archive!=null && Release.ID.equals(archive.packageName) &&
            release.newer(code(installed),installed.versionName) && code(archive)==release.code &&
            release.version.equals(archive.versionName) && archive.applicationInfo!=null &&
            archive.applicationInfo.minSdkVersion<=Build.VERSION.SDK_INT);
        Signature[] trusted=signers(installed);
        Release.require(trusted!=null && trusted.length==1 && Arrays.equals(trusted,signers(archive)));
    }

    private void proceedToInstall() {
        if (available==null || cachedApk==null || !cachedApk.isFile()) {
            stage=Stage.IDLE;
            render();
            return;
        }
        if (!idle()) {
            // Keep verified cache ready; prompt cleanly when user returns idle.
            stage=Stage.CONFIRM;
            render();
            return;
        }
        boolean granted=owner.getPackageManager().canRequestPackageInstalls();
        if (granted) {
            try {
                install();
            } catch (SecurityException|GeneralSecurityException ex) {
                cachedApk.delete();
                cachedApk=null;
                errorTitle="更新校验失败";
                errorDetail="安装前复核未通过，已拦截异常安装包";
                errorAction="重新检查";
                retryDownloadOnError=false;
                stage=Stage.DOWNLOAD_ERROR;
                render();
            } catch (Exception ex) {
                failInstall();
            }
            return;
        }
        // Need unknown-sources install permission first; cached APK is already verified and preserved.
        stage=Stage.CONFIRM;
        render();
        new AlertDialog.Builder(owner)
            .setTitle("允许安装更新 "+available.version)
            .setMessage("安装包已下载并校验通过。请在系统页面允许手机麦克风请求安装应用，返回后再点「立即更新」即可快速拉起安装。")
            .setNegativeButton("暂不",null)
            .setPositiveButton("打开系统页面",(dialog,which) -> {
                if (!idle()) return;
                try {
                    owner.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:"+Release.ID)));
                } catch (Exception ex) { failInstall(); }
            }).show();
    }

    private void install() throws Exception {
        if (!idle() || installing>=0 || available==null || cachedApk==null ||
            !owner.getPackageManager().canRequestPackageInstalls()) return;
        verifyPackage(available,cachedApk);
        PackageInstaller installer=owner.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params=new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(Release.ID);
        params.setSize(available.size);
        if (Build.VERSION.SDK_INT>=31)
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
        installing=installer.createSession(params);
        stage=Stage.INSTALLING;
        main.postDelayed(timeout,30000);
        render();
        try (PackageInstaller.Session session=installer.openSession(installing)) {
            try (InputStream in=new FileInputStream(cachedApk); OutputStream out=session.openWrite("base.apk",0,available.size)) {
                Release.copy(in,out,available.size,System.nanoTime());
                session.fsync(out);
            }
            // The installer supplies the result extras. The receiver is explicit and private.
            Intent result=new Intent(owner,InstallResult.class);
            result.putExtra("phoneMicSession",installing);
            int flags=PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT>=31) flags|=PendingIntent.FLAG_MUTABLE;
            session.commit(PendingIntent.getBroadcast(owner,installing,result,flags).getIntentSender());
        }
    }

    private void failInstall() {
        main.removeCallbacks(timeout);
        if (installing>=0) abandon(owner,installing);
        installing=-1;
        stage=Stage.IDLE;
        dismissed=false;
        statusMessage="未更新，原版可用";
        statusWarning=false;
        available=null;
        availableBase=null;
        render();
    }

    static void abandon(Context context,int id) {
        try {context.getPackageManager().getPackageInstaller().abandonSession(id);}
        catch (RuntimeException ignored) {}
    }

    static void result(Context context,Intent intent) {
        int id=intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID,intent.getIntExtra("phoneMicSession",-1));
        int status=intent.getIntExtra(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_FAILURE);
        AppUpdate screen=current.get();
        if (id<0 || screen==null || id!=screen.installing) {
            if (id>=0 && status==PackageInstaller.STATUS_PENDING_USER_ACTION) abandon(context,id);
            return;
        }
        if (status==PackageInstaller.STATUS_PENDING_USER_ACTION && screen.idle()) {
            Intent prompt=intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (prompt!=null) {
                try {screen.owner.startActivity(prompt);return;}
                catch (RuntimeException ignored) {}
            }
        }
        if (status!=PackageInstaller.STATUS_SUCCESS) screen.failInstall();
        else {
            screen.main.removeCallbacks(screen.timeout);
            screen.installing=-1;
            screen.stage=Stage.IDLE;
            screen.render();
        }
    }
}
