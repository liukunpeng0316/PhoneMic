package local.phonemic;

import java.io.*;
import java.net.MalformedURLException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import javax.net.ssl.HttpsURLConnection;

/** A release is trusted only after checking the signature with the packaged key. */
final class Release {
    static final String REPO="liukunpeng0316/PhoneMic-Releases";
    static final String LATEST_WEB="https://github.com/"+REPO+"/releases/latest";
    static final String LATEST="https://api.github.com/repos/"+REPO+"/releases/latest";
    static final String BASE="https://github.com/"+REPO+"/releases/download/";
    static final String TAG_PATH_PREFIX="/"+REPO+"/releases/tag/";
    static final String RELEASES_PATH="/"+REPO+"/releases";
    static final String RECORD="PhoneMic-release.txt", APK="PhoneMic-Android.apk", ID="local.phonemic";
    static final String N="(0|[1-9][0-9]{0,3})", VERSION=N+"\\."+N, SEMVER=VERSION+"\\."+N,
        ANDROID_VERSION="("+SEMVER+"|"+VERSION+")";
    static final String FILE=" [1-9][0-9]{0,7} [a-f0-9]{64}";

    static final int CONNECT_TIMEOUT_MS=15_000;
    static final int READ_TIMEOUT_MS=25_000;
    static final long META_DEADLINE_NS=60_000_000_000L;
    static final long APK_DEADLINE_NS=180_000_000_000L;
    static final int MAX_ATTEMPTS=3;
    static volatile long[] retryDelaysMs={600L,1500L};

    final String version,hash;
    final int code,size;

    static final class RateLimitException extends IOException {
        RateLimitException(String msg) { super(msg); }
    }

    static final class CancelledException extends IOException {
        CancelledException() { super("已取消"); }
    }

    interface CancelSignal {
        boolean cancelled();
        default void attach(HttpsURLConnection conn) {}
        default void detach(HttpsURLConnection conn) {}
    }

    static final class CancelHandle implements CancelSignal {
        private volatile boolean cancelled;
        private volatile HttpsURLConnection active;

        @Override public boolean cancelled() { return cancelled; }

        @Override public void attach(HttpsURLConnection conn) {
            active=conn;
            if (cancelled && conn!=null) disconnectAsync(conn);
        }

        @Override public void detach(HttpsURLConnection conn) {
            if (active==conn) active=null;
        }

        void cancel() {
            cancelled=true;
            HttpsURLConnection conn=active;
            active=null;
            if (conn!=null) disconnectAsync(conn);
        }

        private static void disconnectAsync(HttpsURLConnection conn) {
            Thread t=new Thread(() -> {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            },"PhoneMic-cancel-io");
            t.setDaemon(true);
            t.start();
        }
    }

    interface ProgressListener {
        void onProgress(long downloaded,long total,int attempt,int maxAttempts);
    }

    static void require(boolean ok) {
        if (!ok) throw new SecurityException("更新校验失败");
    }

    static String base(String tag,boolean draft,boolean preview) {
        require(tag!=null && !draft && !preview && tag.matches("v"+SEMVER));
        return BASE+tag+"/";
    }

    Release(byte[] record,String tag,byte[] modulus) throws GeneralSecurityException {
        require(record.length<=2048 && modulus.length==384);
        for (byte b:record) require(b==10 || (b>=32 && b<=126));
        String[] lines=new String(record,StandardCharsets.US_ASCII).split("\n",-1);
        require(lines.length==6 && lines[5].isEmpty() && lines[4].matches("[A-Za-z0-9+/]{512}"));
        Signature signature=Signature.getInstance("SHA256withRSA");
        signature.initVerify(KeyFactory.getInstance("RSA").generatePublic(
            new RSAPublicKeySpec(new BigInteger(1,modulus),BigInteger.valueOf(65537))));
        signature.update(record,0,record.length-513);
        require(signature.verify(Base64.getDecoder().decode(lines[4])));
        require(lines[0].equals("PhoneMic/1 "+REPO) && lines[1].equals(tag) && tag.matches("v"+SEMVER));
        require(lines[2].matches("PhoneMic-Windows-x64\\.exe "+SEMVER+FILE));
        require(lines[3].matches("PhoneMic-Android\\.apk local\\.phonemic "+ANDROID_VERSION+" [1-9][0-9]{0,8}"+FILE));
        String[] parts=lines[3].split(" ");
        version=parts[2];
        code=Integer.parseInt(parts[3]);
        size=Integer.parseInt(parts[4]);
        hash=parts[5];
        require(size<=32*1024*1024 && Integer.parseInt(lines[2].split(" ")[2])<=48*1024*1024);
    }

    static long number(String name) {
        require(name!=null && name.matches(ANDROID_VERSION));
        String[] digits=name.split("\\.");
        long major=Long.parseLong(digits[0]);
        long minor=Long.parseLong(digits[1]);
        long patch=digits.length==3?Long.parseLong(digits[2]):0L;
        return (major*10000L+minor)*10000L+patch;
    }

    boolean newer(long current,String name) {
        return code>current && number(version)>number(name);
    }

    String statusFor(long current,String name) {
        if (current==code && number(name)==number(version)) return "已是最新版";
        if (current>code && number(name)>number(version)) return "正式版 "+version+" · 本机较新";
        if (newer(current,name)) return "最新版 "+version;
        throw new SecurityException("版本信息不一致");
    }

    void verify(File f) throws Exception {
        require(f.isFile() && f.length()==size);
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        try (InputStream in=new FileInputStream(f)) {
            byte[] buf=new byte[32768];
            int n;
            while ((n=in.read(buf))!=-1) sha.update(buf,0,n);
        }
        StringBuilder text=new StringBuilder();
        for (byte b:sha.digest()) text.append(Integer.toHexString(256+(b&255)).substring(1));
        require(hash.equals(text.toString()));
    }

    static boolean redirect(URL u) {
        String host=u.getHost();
        return "https".equals(u.getProtocol()) && (u.getPort()==-1 || u.getPort()==443) &&
               u.getUserInfo()==null && ("release-assets.githubusercontent.com".equals(host) ||
               "objects.githubusercontent.com".equals(host) || "github-releases.githubusercontent.com".equals(host));
    }

    /** Strictly validate a 302 Location from github.com/<REPO>/releases/latest.
     *  Throws SecurityException on off-whitelist host/scheme/port/userinfo/repo.
     *  Returns null if Location is the releases index or a non-semver tag on github.com. */
    static String parseLatestLocation(String location) {
        require(location!=null && !location.isEmpty());
        URL u;
        try {
            u=new URL(new URL(LATEST_WEB),location);
        } catch (MalformedURLException ex) {
            throw new SecurityException("更新校验失败");
        }
        require("https".equals(u.getProtocol()) && (u.getPort()==-1 || u.getPort()==443) &&
            u.getUserInfo()==null && "github.com".equals(u.getHost()));
        String path=u.getPath();
        require(path!=null && u.getQuery()==null && u.getRef()==null);
        if (RELEASES_PATH.equals(path) || (RELEASES_PATH+"/").equals(path)) return null;
        require(path.startsWith(TAG_PATH_PREFIX));
        String tag=path.substring(TAG_PATH_PREFIX.length());
        if (!tag.matches("v"+SEMVER)) return null;
        return tag;
    }

    /** Parse top-level tag_name, draft, and prerelease from GitHub releases/latest JSON without org.json. */
    static String parseLatestApiTag(byte[] raw) {
        require(raw!=null && raw.length>0 && raw.length<=262144);
        String s=new String(raw,StandardCharsets.UTF_8);
        int len=s.length();
        int i=skipWs(s,0,len);
        require(i<len && s.charAt(i)=='{');
        i=skipWs(s,i+1,len);
        String tag=null;
        Boolean draft=null, prerelease=null;
        if (i<len && s.charAt(i)=='}') {
            throw new SecurityException("更新校验失败");
        }
        while (i<len) {
            require(s.charAt(i)=='"');
            StringBuilder keyBuf=new StringBuilder();
            i=readJsonString(s,i,len,keyBuf);
            String key=keyBuf.toString();
            i=skipWs(s,i,len);
            require(i<len && s.charAt(i)==':');
            i=skipWs(s,i+1,len);
            require(i<len);
            char c=s.charAt(i);
            if (c=='"') {
                StringBuilder valBuf="tag_name".equals(key)?new StringBuilder():null;
                i=readJsonString(s,i,len,valBuf);
                if (valBuf!=null) tag=valBuf.toString();
            } else if (c=='{' || c=='[') {
                i=skipJsonComposite(s,i,len);
            } else {
                int start=i;
                while (i<len) {
                    char ch=s.charAt(i);
                    if (ch==',' || ch=='}' || ch<=' ') break;
                    i++;
                }
                String token=s.substring(start,i);
                if ("draft".equals(key)) {
                    require("true".equals(token) || "false".equals(token));
                    draft="true".equals(token);
                } else if ("prerelease".equals(key)) {
                    require("true".equals(token) || "false".equals(token));
                    prerelease="true".equals(token);
                }
            }
            i=skipWs(s,i,len);
            require(i<len);
            if (s.charAt(i)==',') {
                i=skipWs(s,i+1,len);
                continue;
            }
            require(s.charAt(i)=='}');
            break;
        }
        require(tag!=null && draft!=null && prerelease!=null);
        base(tag,draft,prerelease);
        return tag;
    }

    private static int skipWs(String s,int i,int len) {
        while (i<len) {
            char c=s.charAt(i);
            if (c!=' ' && c!='\t' && c!='\n' && c!='\r') break;
            i++;
        }
        return i;
    }

    private static int readJsonString(String s,int i,int len,StringBuilder out) {
        require(i<len && s.charAt(i)=='"');
        i++;
        while (i<len) {
            char c=s.charAt(i++);
            if (c=='"') return i;
            if (c=='\\') {
                require(i<len);
                char e=s.charAt(i++);
                if (e=='u') {
                    require(i+4<=len);
                    int code=Integer.parseInt(s.substring(i,i+4),16);
                    if (out!=null) out.append((char)code);
                    i+=4;
                } else if (out!=null) {
                    switch (e) {
                        case '"': case '\\': case '/': out.append(e); break;
                        case 'b': out.append('\b'); break;
                        case 'f': out.append('\f'); break;
                        case 'n': out.append('\n'); break;
                        case 'r': out.append('\r'); break;
                        case 't': out.append('\t'); break;
                        default: throw new SecurityException("更新校验失败");
                    }
                }
            } else if (out!=null) {
                out.append(c);
            }
        }
        throw new SecurityException("更新校验失败");
    }

    private static int skipJsonComposite(String s,int i,int len) {
        int depth=0;
        while (i<len) {
            char c=s.charAt(i);
            if (c=='"') {
                i=readJsonString(s,i,len,null);
                continue;
            }
            if (c=='{' || c=='[') depth++;
            else if (c=='}' || c==']') {
                depth--;
                i++;
                if (depth==0) return i;
                continue;
            }
            i++;
        }
        throw new SecurityException("更新校验失败");
    }

    private static void checkCancelled(CancelSignal cancel) throws CancelledException {
        if (cancel!=null && cancel.cancelled()) throw new CancelledException();
    }

    private static void sleepBackoff(int attemptIndex,CancelSignal cancel) throws CancelledException {
        long[] delays=retryDelaysMs;
        if (delays==null || delays.length==0) return;
        long ms=delays[Math.min(attemptIndex,delays.length-1)];
        long end=System.nanoTime()+ms*1_000_000L;
        while (ms>0) {
            checkCancelled(cancel);
            long remMs=(end-System.nanoTime()+999_999L)/1_000_000L;
            if (remMs<=0) break;
            try {
                Thread.sleep(Math.min(50L,remMs));
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new CancelledException();
            }
        }
        checkCancelled(cancel);
    }

    /** Resolve latest formal release tag: prefer github.com /releases/latest 302 Location to bypass
     *  the 60/hr unauthenticated GitHub REST API rate limit; fall back to API if needed. */
    static String resolveLatestTag(CancelSignal cancel) throws IOException {
        checkCancelled(cancel);
        long webStart=System.nanoTime();
        IOException webErr=null;
        try {
            String tag=fetchLatestTagFromWeb(cancel,MAX_ATTEMPTS);
            if (tag!=null) return tag;
        } catch (CancelledException|SecurityException e) {
            throw e;
        } catch (IOException e) {
            webErr=e;
        }
        checkCancelled(cancel);
        // If web already exhausted >20s (e.g., dead/blackholed network), keep fallback quick (1 attempt).
        int apiAttempts=(System.nanoTime()-webStart>20_000_000_000L)?1:MAX_ATTEMPTS;
        try {
            byte[] json=fetchBytesWithRetry(LATEST,262144,META_DEADLINE_NS,cancel,apiAttempts);
            return parseLatestApiTag(json);
        } catch (CancelledException|SecurityException|FileNotFoundException|RateLimitException e) {
            throw e;
        } catch (IOException apiErr) {
            if (webErr instanceof RateLimitException) throw webErr;
            throw apiErr;
        }
    }

    static String fetchLatestTagFromWeb(CancelSignal cancel,int maxAttempts) throws IOException {
        IOException lastErr=null;
        for (int attempt=1;attempt<=maxAttempts;attempt++) {
            checkCancelled(cancel);
            HttpsURLConnection conn=null;
            try {
                conn=(HttpsURLConnection)new URL(LATEST_WEB).openConnection();
                if (cancel!=null) cancel.attach(conn);
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setUseCaches(false);
                conn.setRequestProperty("User-Agent","PhoneMic");
                conn.setRequestProperty("Accept-Encoding","identity");
                int status=conn.getResponseCode();
                checkCancelled(cancel);
                if (status==301 || status==302 || status==303 || status==307 || status==308) {
                    String loc=conn.getHeaderField("Location");
                    return parseLatestLocation(loc);
                }
                if (status==404) throw new FileNotFoundException();
                if (status==403 || status==429) throw new RateLimitException("HTTP "+status);
                throw new IOException("HTTP "+status);
            } catch (CancelledException|SecurityException|FileNotFoundException|RateLimitException e) {
                throw e;
            } catch (IOException e) {
                checkCancelled(cancel);
                lastErr=e;
                if (attempt<maxAttempts) sleepBackoff(attempt-1,cancel);
            } finally {
                if (cancel!=null && conn!=null) cancel.detach(conn);
                if (conn!=null) conn.disconnect();
            }
        }
        throw lastErr!=null?lastErr:new IOException("检查超时");
    }

    static byte[] read(InputStream input,int max) throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        copy(input,out,max,System.nanoTime());
        return out.toByteArray();
    }

    static void copy(InputStream in,OutputStream out,int max,long start) throws IOException {
        copy(in,out,max,start,META_DEADLINE_NS,null,null,1,1);
    }

    static int copy(InputStream in,OutputStream out,int max,long start,long deadlineNs,
                    CancelSignal cancel,ProgressListener progress,int attempt,int maxAttempts) throws IOException {
        byte[] buffer=new byte[32768];
        int total=0,n;
        long lastNotifyNs=0;
        while ((n=in.read(buffer))!=-1) {
            checkCancelled(cancel);
            require((total+=n)<=max);
            long now=System.nanoTime();
            if (now-start>deadlineNs) throw new SocketTimeoutException("超时");
            out.write(buffer,0,n);
            if (progress!=null && (now-lastNotifyNs>=50_000_000L || total==max)) {
                lastNotifyNs=now;
                progress.onProgress(total,max,attempt,maxAttempts);
            }
        }
        checkCancelled(cancel);
        if (progress!=null) progress.onProgress(total,max,attempt,maxAttempts);
        return total;
    }

    static byte[] fetch(String url,int limit) throws IOException {
        return fetchBytesWithRetry(url,limit,META_DEADLINE_NS,null,MAX_ATTEMPTS);
    }

    static byte[] fetchManifest(String url,CancelSignal cancel) throws IOException {
        return fetchBytesWithRetry(url,2048,META_DEADLINE_NS,cancel,MAX_ATTEMPTS);
    }

    static byte[] fetchBytesWithRetry(String url,int limit,long deadlineNs,
                                      CancelSignal cancel,int maxAttempts) throws IOException {
        IOException lastErr=null;
        for (int attempt=1;attempt<=maxAttempts;attempt++) {
            checkCancelled(cancel);
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            try {
                fetchOnce(url,limit,out,deadlineNs,cancel,null,attempt,maxAttempts);
                return out.toByteArray();
            } catch (CancelledException|SecurityException|FileNotFoundException|RateLimitException e) {
                throw e;
            } catch (IOException e) {
                checkCancelled(cancel);
                lastErr=e;
                if (attempt<maxAttempts) sleepBackoff(attempt-1,cancel);
            }
        }
        throw lastErr!=null?lastErr:new IOException("请求失败");
    }

    static void fetch(String url,int limit,OutputStream out) throws IOException {
        fetchOnce(url,limit,out,APK_DEADLINE_NS,null,null,1,1);
    }

    /** Idempotent APK download to a temp file: truncates/clears before each retry,
     *  supports live progress callbacks and immediate cancellation. */
    static void downloadFile(String url,int expectedSize,File temp,
                             CancelSignal cancel,ProgressListener progress) throws IOException {
        IOException lastErr=null;
        for (int attempt=1;attempt<=MAX_ATTEMPTS;attempt++) {
            checkCancelled(cancel);
            if (temp.exists()) temp.delete();
            if (progress!=null) progress.onProgress(0,expectedSize,attempt,MAX_ATTEMPTS);
            try {
                int got;
                try (FileOutputStream out=new FileOutputStream(temp,false)) {
                    got=fetchOnce(url,expectedSize,out,APK_DEADLINE_NS,cancel,progress,attempt,MAX_ATTEMPTS);
                }
                if (got!=expectedSize) {
                    throw new IOException("下载不完整("+got+"/"+expectedSize+")");
                }
                return;
            } catch (CancelledException|SecurityException|RateLimitException e) {
                temp.delete();
                throw e;
            } catch (IOException e) {
                temp.delete();
                checkCancelled(cancel);
                lastErr=e;
                if (attempt<MAX_ATTEMPTS) sleepBackoff(attempt-1,cancel);
            }
        }
        temp.delete();
        throw lastErr!=null?lastErr:new IOException("下载失败");
    }

    private static int fetchOnce(String url,int limit,OutputStream out,long deadlineNs,
                                 CancelSignal cancel,ProgressListener progress,
                                 int attempt,int maxAttempts) throws IOException {
        URL target=new URL(url);
        long start=System.nanoTime();
        for (int hop=0;hop<4;hop++) {
            checkCancelled(cancel);
            HttpsURLConnection connection=(HttpsURLConnection)target.openConnection();
            if (cancel!=null) cancel.attach(connection);
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
                connection.setReadTimeout(READ_TIMEOUT_MS);
                connection.setUseCaches(false);
                connection.setRequestProperty("User-Agent","PhoneMic");
                connection.setRequestProperty("Accept-Encoding","identity");
                int status=connection.getResponseCode();
                checkCancelled(cancel);
                if (status==301 || status==302 || status==303 || status==307 || status==308) {
                    String loc=connection.getHeaderField("Location");
                    require(loc!=null && !loc.isEmpty());
                    try { target=new URL(loc); }
                    catch (MalformedURLException ex) { throw new SecurityException("更新校验失败"); }
                    require(redirect(target));
                    continue;
                }
                if (status==403 || status==429) throw new RateLimitException("HTTP "+status);
                if (status==404 && (LATEST.equals(url) || LATEST_WEB.equals(url))) throw new FileNotFoundException();
                if (status!=200) throw new IOException("HTTP "+status);
                require(connection.getContentLengthLong()<=limit);
                try (InputStream in=connection.getInputStream()) {
                    return copy(in,out,limit,start,deadlineNs,cancel,progress,attempt,maxAttempts);
                }
            } finally {
                if (cancel!=null) cancel.detach(connection);
                connection.disconnect();
            }
        }
        throw new IOException("重定向过多");
    }
}
