using System;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Reflection;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using Microsoft.Win32;

public static class Payload {
    public const string DriverHash="BC44E8974191A5A2427D6C979E2DAB08DBB09925F3F435DFA2F0BA3E45B6EB90";
    const string SetupHash="734C35DFA6D98F48782A451633CEB471166EC70D60482FD89A1123D0EE3C4F41";
    public const string DriverResource="VBCABLE_Driver_Pack46.zip";
    public static string Hash(Stream stream) {
        using(var hash=SHA256.Create())return BitConverter.ToString(hash.ComputeHash(stream)).Replace("-","");
    }
    static Stream Resource(string name) {
        return typeof(Payload).Assembly.GetManifestResourceStream(name);
    }
    static void Extract(Stream input,string dir,bool reuse) {
        Directory.CreateDirectory(dir);
        using(var zip=new ZipArchive(input,ZipArchiveMode.Read)) {
            foreach(var item in zip.Entries) {
                string path=AppPaths.Child(dir,item.FullName);
                Directory.CreateDirectory(Path.GetDirectoryName(path));
                using(var dest=new FileStream(path,reuse?FileMode.Create:FileMode.CreateNew,FileAccess.Write,FileShare.None))
                using(var src=item.Open()) src.CopyTo(dest);
            }
        }
    }
    public static void ExtractApp(string dir,bool reuse) {
        using(var input=Resource("receiver.zip")) Extract(input,dir,reuse);
    }
    public static string License() {
        using(var input=Resource(DriverResource))
        using(var zip=new ZipArchive(input,ZipArchiveMode.Read))
        using(var reader=new StreamReader(zip.GetEntry("readme.txt").Open(),System.Text.Encoding.GetEncoding(1252))) {
            string text=reader.ReadToEnd();
            return text.Substring(text.IndexOf("LICENSE AGREEMENT FOR END-USER",StringComparison.Ordinal));
        }
    }
    public static string PrepareDriver(string dir) {
        using(var input=Resource(DriverResource)) {
            if(Hash(input)!=DriverHash) throw new IOException("VB-CABLE 原包校验未通过，已停止。");
            input.Position=0;
            Extract(input,dir,false);
        }
        string exe=Path.Combine(dir,"VBCABLE_Setup_x64.exe");
        using(var file=File.OpenRead(exe)) if(Hash(file)!=SetupHash) throw new IOException("驱动安装程序校验失败。");
        var cert=new X509Certificate2(X509Certificate.CreateFromSignedFile(exe));
        if(!cert.GetNameInfo(X509NameType.SimpleName,false).Equals("BUREL VINCENT Entrepreneur individuel"))
            throw new IOException("驱动安装程序发布者不匹配。");
        return exe;
    }
    static Version VersionNow {get {return typeof(Payload).Assembly.GetName().Version;}}
    public static void CheckVersion(bool updating) {
        if(!File.Exists(AppPaths.App)) {
            if(updating) throw new IOException("未找到原程序。");
            return;
        }
        var prior=AssemblyName.GetAssemblyName(AppPaths.App);
        if(prior.Name!="PhoneMic" || prior.Version>VersionNow || (updating && prior.Version==VersionNow))
            throw new IOException("版本或应用不匹配，不能降级安装。");
    }
    static bool RetiredModule(string file) {
        // Omit only the exact root module shipped in 1.6.0. Preserve local edits.
        if(!Path.GetFileName(file).Equals("usb_pcm.py",StringComparison.OrdinalIgnoreCase)) return false;
        using(var stream=File.OpenRead(file))
            return Hash(stream)=="85A5F3CD383E267FEF2B5ADD1811637B1D0CBD3C48BF3C6CAD683D7AA3D776F9";
    }
    static void CopyTree(string from,string to,bool root=true) {
        if(AppPaths.Reparse(from)) throw new IOException("安装目录含链接，无法安全更新。");
        Directory.CreateDirectory(to);
        foreach(string file in Directory.GetFiles(from)) {
            if(AppPaths.Reparse(file)) throw new IOException("安装文件含链接。");
            if(root && RetiredModule(file)) continue;
            File.Copy(file,Path.Combine(to,Path.GetFileName(file)),false);
        }
        foreach(string dir in Directory.GetDirectories(from)) CopyTree(dir,Path.Combine(to,Path.GetFileName(dir)),false);
    }
    // Prepare the complete tree on the same volume before renaming anything.
    // Keep the previous version available if staging, swapping or registration fails.
    public static void ReplaceApp(string dir,Action commit) {
        string suffix=Guid.NewGuid().ToString("N");
        string next=dir+".next-"+suffix, old=dir+".previous-"+suffix;
        if(Directory.Exists(next) || Directory.Exists(old)) throw new IOException();
        if(Directory.Exists(dir)) CopyTree(dir,next);
        ExtractApp(next,true);
        if(AssemblyName.GetAssemblyName(Path.Combine(next,"PhoneMic.exe")).Version!=VersionNow)
            throw new InvalidDataException("新版文件不完整。");
        bool prior=Directory.Exists(dir);
        if(prior) Directory.Move(dir,old);
        try {
            Directory.Move(next,dir);
            try { commit(); }
            catch { Directory.Move(dir,next); throw; }
        } catch {
            if(prior) Directory.Move(old,dir);
            throw;
        }
        // All user files have been carried forward. Keep the prior tree until commit succeeds.
        if(prior) try {Directory.Delete(old,true);} catch(IOException) {} catch(UnauthorizedAccessException) {}
    }
    public static void Upgrade() {
        CheckVersion(true);
        if(!AppPaths.Consented() || File.Exists(AppPaths.Journal)) throw new IOException("请先在原版本中完成麦克风恢复。");
        string exe=typeof(Payload).Assembly.Location;
        var source=new DirectoryInfo(Path.GetDirectoryName(exe));
        if(!source.Parent.FullName.Equals(Updates.Cache,StringComparison.OrdinalIgnoreCase)) throw new IOException("更新位置不正确。");
        Updates.StartChoice(VersionNow.ToString(3)+" "+source.Name,Updates.Cache,
            AssemblyName.GetAssemblyName(AppPaths.App).Version,delegate(string verified) {
                if(!String.Equals(verified,exe,StringComparison.OrdinalIgnoreCase)) throw new IOException("安装程序不匹配。");
            });
        using(var key=Registry.CurrentUser.OpenSubKey(AppPaths.Uninstall,true)) {
            if(key==null || (string)key.GetValue("InstallLocation")!=AppPaths.Home) throw new IOException("未找到原安装记录。");
            ReplaceApp(AppPaths.Home,delegate {key.SetValue("DisplayVersion",VersionNow.ToString(3));});
        }
    }
    public static void Register(bool desktop) {
        var dir=AppPaths.Home;
        bool existing=false;
        using(var key=Registry.CurrentUser.OpenSubKey(AppPaths.Uninstall)) {
            existing=key!=null && (string)key.GetValue("InstallLocation")==dir;
        }
        if(Directory.Exists(dir) && !existing && Directory.EnumerateFileSystemEntries(dir).Any())
            throw new IOException("安装目录已有其他文件，已停止以保护原文件。");
        ReplaceApp(dir,delegate {
          File.WriteAllText(AppPaths.Child(dir,AppPaths.ConsentFile),AppPaths.ConsentValue);
          using(var key=Registry.CurrentUser.CreateSubKey(AppPaths.Uninstall)) {
            key.SetValue("DisplayName","手机麦克风 PhoneMic");
            key.SetValue("DisplayIcon",AppPaths.App);
            key.SetValue("DisplayVersion",VersionNow.ToString(3));
            key.SetValue("InstallLocation",dir);
            key.SetValue("UninstallString","\""+AppPaths.App+"\" /uninstall");
            key.SetValue("NoModify",1);
            key.SetValue("NoRepair",1);
          }
          AppPaths.Shortcut(AppPaths.Link,false);
          if(desktop) AppPaths.Shortcut(AppPaths.Desktop,false);
        });
    }
}
