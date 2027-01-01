using System;
using System.IO;
using System.Linq;
using System.Text;
using System.Threading;

// Slots 0..2 are playback. Only the installer may compensate for Windows changing
// these while a *new* driver is installed. Live sessions own capture slots 3..5.
public static class DriverInstall {
    public static bool Run(bool consent,IAudio audio,Action install,Action register) {
        if(!consent) throw new UnauthorizedAccessException("请先阅读并同意安装和自动切换说明。");
        bool added=!audio.Installed();
        if(added) {
            var before=audio.Snapshot();
            try {install();}
            finally {Protect(audio,before);}
            if(!audio.Installed()) throw new IOException("驱动未就绪。请先重启电脑，再用本安装程序重试。");
        }
        register();
        return added;
    }
    public static void Protect(IAudio audio,string[] before) {
        // Retry independent roles on transient failures. Never undo another
        // choice, or pick an arbitrary replacement when the old device is gone.
        for(int attempt=0;attempt<3;attempt++) {
            bool error=false;
            var devices=audio.Devices();
            for(int i=0;i<6;i++) {
                var current=audio.Snapshot()[i];
                bool changed=!String.IsNullOrEmpty(before[i]) && before[i]!=current &&
                    devices.Any(d=>d.Id==current && d.Flow==i/3 && d.Basic);
                if(!changed) continue;
                try {
                    if(devices.Any(d=>d.Id==before[i] && d.Flow==i/3) && audio.Snapshot()[i]==current)
                        audio.SetDefault(i,before[i]);
                    if(audio.Snapshot()[i]==current) error=true;
                } catch(Exception) {error=true;}
            }
            if(!error) return;
            Thread.Sleep(200);
        }
        throw new IOException("未能还原安装前的声音设备。请接回原设备，检查 Windows 声音设置并重启。");
    }
}

public sealed class MicLease {
    readonly IAudio audio;
    readonly string journal;
    readonly bool consent;
    public MicLease(IAudio audio,string journal,bool consent) {
        this.audio=audio; this.journal=journal; this.consent=consent;
    }
    void RequireConsent() {
        if(!consent) throw new UnauthorizedAccessException();
    }
    public void Start(CablePair pair) {
        RequireConsent();
        if(File.Exists(journal)) throw new IOException("上次的麦克风还没有恢复。");
        var devices=audio.Devices();
        var found=CablePair.Find(devices);
        if(found==null || found.Render!=pair.Render || found.Capture!=pair.Capture)
            throw new IOException("虚拟音频线已改变。");
        var old=audio.Snapshot().Skip(3).ToArray();
        if(old.Any(id=>String.IsNullOrEmpty(id) || !devices.Any(d=>d.Flow==1 && d.Id==id)))
            throw new IOException("无法安全记住原麦克风。");
        if(old.All(id=>id==pair.Capture)) return;
        // Durably record all capture roles *before* changing the first one.
        // A failed write must leave the defaults untouched.
        string tmp=journal+"."+Guid.NewGuid().ToString("N");
        byte[] data=Encoding.UTF8.GetBytes(String.Join("\n",new[]{pair.Capture}.Concat(old)));
        using(var f=new FileStream(tmp,FileMode.CreateNew,FileAccess.Write,FileShare.None)) {
            f.Write(data,0,data.Length);
            f.Flush(true);
        }
        File.Move(tmp,journal);
        try {
            for(int i=0;i<3;i++) {
                var now=audio.Snapshot()[i+3];
                if(now==pair.Capture) continue;
                if(now!=old[i]) throw new IOException("麦克风已被切换。");
                audio.SetDefault(i+3,pair.Capture);
            }
            if(!Current(pair)) throw new IOException("Windows 未切换到手机。");
        } catch { Recover(); throw; }
    }
    public bool Current(CablePair pair) {
        var found=CablePair.Find(audio.Devices());
        return found!=null && found.Render==pair.Render && found.Capture==pair.Capture &&
               audio.Snapshot().Skip(3).All(id=>id==pair.Capture);
    }
    public void Recover() {
        RequireConsent();
        if(!File.Exists(journal)) return;
        var saved=File.ReadAllLines(journal,Encoding.UTF8);
        if(saved.Length!=4 || saved.Any(String.IsNullOrEmpty)) throw new IOException("恢复记录不完整。");
        for(int attempt=0;attempt<3;attempt++) {
            bool retry=false;
            var devices=audio.Devices();
            for(int role=0;role<3;role++) {
                int i=role+3;
                string old=saved[role+1],target=saved[0];
                if(old==target) continue;
                try {
                    // Compare again for EACH role, including after a partial switch or crash.
                    if(audio.Snapshot()[i]!=target) continue;
                    if(!devices.Any(d=>d.Id==target && d.Basic && d.Flow==1) ||
                       !devices.Any(d=>d.Id==old && d.Flow==1)) {retry=true;continue;}
                    if(audio.Snapshot()[i]==target) audio.SetDefault(i,old);
                    if(audio.Snapshot()[i]==target) retry=true;
                } catch(Exception) {retry=true;}
            }
            if(!retry) {File.Delete(journal);return;}
            Thread.Sleep(150);
        }
        throw new IOException("原麦克风暂时无法恢复。请接回设备，再重新打开手机麦克风。");
    }
}
