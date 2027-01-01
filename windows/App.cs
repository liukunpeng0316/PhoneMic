using System;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Text;
using System.Threading;
using System.Windows.Forms;
using Microsoft.Win32;

[assembly:AssemblyTitle("手机麦克风")]
[assembly:AssemblyProduct("PhoneMic")]
[assembly:AssemblyVersion("1.6.2.0")]

public static class AppPaths {
    public static readonly string Home=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"Programs","PhoneMic");
    public static readonly string Link=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Programs),"手机麦克风 PhoneMic.lnk");
    public static readonly string Desktop=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory),"手机麦克风 PhoneMic.lnk");
    public static readonly string App=Path.Combine(Home,"PhoneMic.exe");
    public const string ConsentFile="audio-consent.v1";
    public const string ConsentValue="PhoneMic:protect-install-and-temporary-capture-v1";
    public static readonly string Journal=Path.Combine(Home,"mic.restore");
    public static bool Consented() {
        string file=Child(Home,ConsentFile);
        return File.Exists(file) && File.ReadAllText(file)==ConsentValue;
    }
    public const string Uninstall=@"Software\Microsoft\Windows\CurrentVersion\Uninstall\PhoneMic.Local";
    public const string LockName=@"Local\PhoneMic.BlueReceiver.1";
    public static bool Reparse(string path) {
        return (File.GetAttributes(path) & FileAttributes.ReparsePoint)!=0;
    }
    public static string Child(string root,string rel) {
        string prefix=Path.GetFullPath(root).TrimEnd('\\')+"\\";
        string full=Path.GetFullPath(Path.Combine(root,rel));
        if(!full.StartsWith(prefix,StringComparison.OrdinalIgnoreCase) || rel.Contains(":"))
            throw new IOException("文件路径不在安装目录中。");
        for (var d=new DirectoryInfo(Path.GetDirectoryName(full));d!=null && d.FullName.Length>=prefix.Length-1;d=d.Parent)
            if(d.Exists && Reparse(d.FullName)) throw new IOException("安装目录不能是目录链接。");
        if(File.Exists(full) && Reparse(full)) throw new IOException("请先检查已有的链接文件。");
        return full;
    }
    public static void Shortcut(string path,bool remove) {
        if(remove && !File.Exists(path)) return;
        dynamic shell=Activator.CreateInstance(Type.GetTypeFromProgID("WScript.Shell"));
        dynamic link=shell.CreateShortcut(path);
        if(File.Exists(path) && !String.Equals((string)link.TargetPath,App,StringComparison.OrdinalIgnoreCase))
            throw new IOException("已存在同名的其他快捷方式，已保留。");
        if(remove) { File.Delete(path); return; }
        link.TargetPath=App;
        link.WorkingDirectory=Home;
        link.IconLocation=App+",0";
        link.Description="安卓蓝牙麦克风接收端";
        link.Save();
    }
}

#if LAUNCHER
public static class ReceiverLauncher {
    const string ShowName=AppPaths.LockName+".Show";
    static bool Wake() {
        EventWaitHandle existing;
        if(!EventWaitHandle.TryOpenExisting(ShowName,out existing)) return false;
        using(existing) return existing.Set();
    }
    static int Run(string root) {
        string py=Path.Combine(root,"runtime","pythonw.exe");
        var start=new ProcessStartInfo(py,"-I -B -m desktop");
        start.WorkingDirectory=root;
        start.UseShellExecute=false;
        start.EnvironmentVariables["TCL_LIBRARY"]=Path.Combine(root,"runtime","tcl","tcl8.6");
        start.EnvironmentVariables["TK_LIBRARY"]=Path.Combine(root,"runtime","tcl","tk8.6");
        start.EnvironmentVariables.Remove("TCLLIBPATH");
        start.EnvironmentVariables["PHONEMIC_SHOW"]=ShowName;
        start.EnvironmentVariables["PHONEMIC_UPDATES"]=Updates.InstalledHere()?"1":"0";
        using(var show=new EventWaitHandle(false,EventResetMode.AutoReset,ShowName))
        using(var proc=Process.Start(start)) { proc.WaitForExit(); return proc.ExitCode; }
    }
    static void Remove() {
        if(!File.Exists(AppPaths.App) || AppPaths.Reparse(AppPaths.Home)) return;
        using(var key=Registry.CurrentUser.OpenSubKey(AppPaths.Uninstall))
            if(key==null || (string)key.GetValue("InstallLocation")!=AppPaths.Home) return;
        if(MessageBox.Show("卸载电脑端和它的快捷方式？\n\n会保留共享的 VB-CABLE 驱动和其他文件。","卸载手机麦克风",
            MessageBoxButtons.YesNo,MessageBoxIcon.Question,MessageBoxDefaultButton.Button2)!=DialogResult.Yes) return;
        Guard.RecoverPending();
        AppPaths.Shortcut(AppPaths.Link,true);
        AppPaths.Shortcut(AppPaths.Desktop,true);
        string[] files;
        using(var r=new StreamReader(Assembly.GetExecutingAssembly().GetManifestResourceStream("owned.txt"),Encoding.UTF8))
            files=r.ReadToEnd().Split(new char[]{'\n','\r'},StringSplitOptions.RemoveEmptyEntries);
        var paths=files.Select(f=>AppPaths.Child(AppPaths.Home,f)).ToArray();
        foreach(string f in paths) if(File.Exists(f)) File.Delete(f);
        foreach(string f in paths) {
            var d=new DirectoryInfo(Path.GetDirectoryName(f));
            while(d!=null && d.FullName.Length>AppPaths.Home.Length && d.Exists && !d.EnumerateFileSystemInfos().Any()) {
                var parent=d.Parent; d.Delete(false); d=parent;
            }
        }
        if(Directory.Exists(AppPaths.Home) && !Directory.EnumerateFileSystemEntries(AppPaths.Home).Any())
            Directory.Delete(AppPaths.Home,false);
        Registry.CurrentUser.DeleteSubKey(AppPaths.Uninstall,false);
        MessageBox.Show("电脑端已卸载。共享的 VB-CABLE 驱动仍然保留。","手机麦克风");
    }
    [STAThread] public static void Main(string[] args) {
        if(args.Length==1 && args[0]=="/check-update") {
            Updates.Download();
            return;
        }
        if(args.Length==1 && args[0]=="/audio-guard") {
            try {Guard.Run();} catch {Environment.ExitCode=1;}
            return;
        }
        try {
            if(args.Length==1 && args[0]=="/uninstall") {
                string temp=Path.Combine(Path.GetTempPath(),"PhoneMic-"+Guid.NewGuid().ToString("N")+".exe");
                File.Copy(Application.ExecutablePath,temp,false);
                Process.Start(new ProcessStartInfo(temp,"/remove"){UseShellExecute=false});
                return;
            }
            bool fresh;
            using(var mutex=new Mutex(true,AppPaths.LockName,out fresh)) {
                if(!fresh) {
                    if(args.Length==0 && Wake()) return;
                    MessageBox.Show("已有接收端或安装向导在运行。需要退出时，请右键点电脑右下角的手机麦克风图标，选择「退出手机麦克风」。","手机麦克风");
                    return;
                }
                if(args.Length==1 && args[0]=="/remove") { Remove(); return; }
                var root=AppDomain.CurrentDomain.BaseDirectory;
                int code;
                try {code=Run(root);}
                finally {
                    if(root.TrimEnd('\\').Equals(AppPaths.Home,StringComparison.OrdinalIgnoreCase))
                        Guard.RecoverPending();
                }
                if(code==73 && Updates.InstalledHere()) {
                    try { Updates.Launch(); return; }
                    catch {
                        MessageBox.Show("更新包验证或启动失败。将重新打开原版本。","手机麦克风");
                        code=Run(root);
                        Guard.RecoverPending();
                    }
                }
                if(code!=0)
                    MessageBox.Show("接收端启动失败，请重新运行安装程序修复。","手机麦克风");
            }
        } catch(Exception ex) {MessageBox.Show(ex.Message,"手机麦克风");}
    }
}
#endif
