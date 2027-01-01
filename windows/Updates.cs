using System;
using System.IO;
using System.Diagnostics;
using System.Net;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using System.Web.Script.Serialization;

// Transport is untrusted. Only the pinned release key authorizes a specific build.
public sealed class Updates {
    [ComImport,Guid("73db1241-1e85-4581-8e4f-a81e1d0f8c57"),InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface Attachment {
        void SetClientTitle([MarshalAs(UnmanagedType.LPWStr)]string title);
        void SetClientGuid(ref Guid guid);
        void SetLocalPath([MarshalAs(UnmanagedType.LPWStr)]string path);
        void SetFileName([MarshalAs(UnmanagedType.LPWStr)]string name);
        void SetSource([MarshalAs(UnmanagedType.LPWStr)]string source);
        void SetReferrer([MarshalAs(UnmanagedType.LPWStr)]string url);
        void CheckPolicy();
        void Prompt(IntPtr owner,int prompt,out int action);
        void Save();
    }
    const string Repo="liukunpeng0316/PhoneMic-Releases";
    const string Latest="https://api.github.com/repos/"+Repo+"/releases/latest";
    const string Base="https://github.com/"+Repo+"/releases/download/";
    public const string Manifest="PhoneMic-release.txt", Package="PhoneMic-Windows-x64.exe";
    public static readonly string Cache=AppPaths.Home+".Updates";
    const string Number=@"(0|[1-9][0-9]{0,3})";
    const string Sem=Number+@"\."+Number+@"\."+Number;
    const string AndroidVer="("+Sem+"|"+Number+@"\."+Number+")";
    const string Digest="[a-f0-9]{64}";
    public Version Target;
    public string Hash;
    public int Size;
    public string Tag;
    public class Release {
        public bool? draft {get;set;}
        public bool? prerelease {get;set;}
        public string tag_name {get;set;}
    }
    static void Require(bool ok) {
        if(!ok) throw new InvalidDataException("更新校验未通过");
    }
    static bool Matches(string text,string expr) {
        return text!=null && Regex.IsMatch(text,@"\A"+expr+@"\z",RegexOptions.CultureInvariant);
    }
    static byte[] Key() {
        using(var s=typeof(Updates).Assembly.GetManifestResourceStream("update-public.txt"))
        using(var r=new StreamReader(s)) return Convert.FromBase64String(r.ReadToEnd());
    }
    public static Updates Parse(byte[] data,string expectedTag) {
        Require(data.Length<=2048);
        foreach(byte b in data) Require(b==10 || (b>=32 && b<=126));
        string[] lines=Encoding.ASCII.GetString(data).Split('\n');
        Require(lines.Length==6 && lines[5]=="" && Matches(lines[4],"[A-Za-z0-9+/]{512}"));
        byte[] signed=Encoding.ASCII.GetBytes(String.Join("\n",lines,0,4)+"\n");
        byte[] modulus=Key();
        Require(modulus.Length==384);
        using(var rsa=RSA.Create()) {
            rsa.ImportParameters(new RSAParameters {Modulus=modulus,Exponent=new byte[]{1,0,1}});
            Require(rsa.VerifyData(signed,Convert.FromBase64String(lines[4]),HashAlgorithmName.SHA256,RSASignaturePadding.Pkcs1));
        }
        Require(lines[0]=="PhoneMic/1 "+Repo && Matches(lines[1],"v"+Sem) && (expectedTag==null || lines[1]==expectedTag));
        Require(Matches(lines[2],Regex.Escape(Package)+" "+Sem+" [1-9][0-9]{0,7} "+Digest));
        Require(Matches(lines[3],@"PhoneMic-Android\.apk local\.phonemic "+AndroidVer+" [1-9][0-9]{0,8} [1-9][0-9]{0,7} "+Digest));
        string[] win=lines[2].Split(' ');
        int size=int.Parse(win[2]);
        Require(size<=48*1024*1024 && int.Parse(lines[3].Split(' ')[4])<=32*1024*1024);
        return new Updates {Target=new Version(win[1]+".0"),Size=size,Hash=win[3],Tag=lines[1]};
    }
    public static bool ValidRedirect(Uri uri) {
        return uri.Scheme=="https" && uri.Port==443 && uri.UserInfo.Length==0 &&
            (uri.Host=="release-assets.githubusercontent.com" || uri.Host=="objects.githubusercontent.com" ||
             uri.Host=="github-releases.githubusercontent.com");
    }
    public static byte[] Fetch(string url,int max) {
        Uri u=new Uri(url);
        var timer=Stopwatch.StartNew();
        for(int hop=0;hop<4;hop++) {
            var request=(HttpWebRequest)WebRequest.Create(u);
            request.Method="GET";
            request.UserAgent="PhoneMic";
            request.AllowAutoRedirect=false;
            request.Timeout=10000;
            request.ReadWriteTimeout=10000;
            request.UseDefaultCredentials=false;
            request.CachePolicy=new System.Net.Cache.RequestCachePolicy(System.Net.Cache.RequestCacheLevel.NoCacheNoStore);
            using(var res=(HttpWebResponse)request.GetResponse()) {
                int code=(int)res.StatusCode;
                if(code==301 || code==302 || code==303 || code==307 || code==308) {
                    u=new Uri(res.Headers["Location"],UriKind.Absolute);
                    Require(ValidRedirect(u));
                    continue;
                }
                Require(code==200 && res.ContentLength<=max);
                using(var input=res.GetResponseStream())
                using(var dest=new MemoryStream()) {
                    byte[] buffer=new byte[32768];
                    int n;
                    while((n=input.Read(buffer,0,buffer.Length))>0) {
                        Require(dest.Length+n<=max);
                        if(timer.Elapsed.TotalSeconds>60) throw new IOException();
                        dest.Write(buffer,0,n);
                    }
                    return dest.ToArray();
                }
            }
        }
        throw new IOException();
    }
    // Keep a read-only handle until CreateProcess has opened the exact checked image.
    public void Verified(string path,Version current,Action<string> accept) {
        Require(Target>current && !AppPaths.Reparse(path));
        using(var input=new FileStream(path,FileMode.Open,FileAccess.Read,FileShare.Read))
        using(var sha=SHA256.Create()) {
            Require(input.Length==Size && BitConverter.ToString(sha.ComputeHash(input)).Replace("-","").ToLowerInvariant()==Hash);
            var assembly=AssemblyName.GetAssemblyName(path);
            Require(assembly.Name=="Setup" && assembly.Version==Target &&
                    assembly.ProcessorArchitecture==ProcessorArchitecture.Amd64 &&
                    FileVersionInfo.GetVersionInfo(path).ProductName=="PhoneMic");
            accept(path);
        }
    }
    static void WriteNew(string path,byte[] data) {
        using(var stream=new FileStream(path,FileMode.CreateNew,FileAccess.Write,FileShare.None)) stream.Write(data,0,data.Length);
    }
    public static string Check(Func<string,int,byte[]> fetch,Version current,string cache) {
        byte[] json=fetch(Latest,262144);
        if(json==null) return "EMPTY";
        var latest=new JavaScriptSerializer { MaxJsonLength=262144,RecursionLimit=30 }.Deserialize<Release>(Encoding.UTF8.GetString(json));
        Require(latest!=null && latest.draft==false && latest.prerelease==false && Matches(latest.tag_name,"v"+Sem));
        string url=Base+latest.tag_name+"/";
        byte[] record=fetch(url+Manifest,2048);
        Updates info=Parse(record,latest.tag_name);
        string version=info.Target.ToString(3);
        if(info.Target==current) return "LATEST "+version;
        if(info.Target<current) return "AHEAD "+version;
        Directory.CreateDirectory(cache);
        string run=AppPaths.Child(cache,info.Hash.Substring(0,32));
        if(Directory.Exists(run)) {
            string ticket=version+" "+Path.GetFileName(run);
            try {
                string manifest=AppPaths.Child(run,Manifest);
                Require(new FileInfo(manifest).Length<=2048);
                var saved=Parse(File.ReadAllBytes(manifest),latest.tag_name);
                Require(saved.Hash==info.Hash && saved.Target==info.Target);
                saved.Verified(AppPaths.Child(run,Package),current,delegate{});
                return "READY "+ticket;
            } catch {run=AppPaths.Child(cache,Guid.NewGuid().ToString("N"));}
        }
        byte[] file=fetch(url+Package,info.Size);
        Require(file.Length==info.Size);
        Directory.CreateDirectory(run);
        string exe=AppPaths.Child(run,Package);
        bool created=false;
        try {
            WriteNew(exe,file);
            created=true;
            info.Verified(exe,current,delegate{});
            WriteNew(AppPaths.Child(run,Manifest),record);
            return "READY "+version+" "+Path.GetFileName(run);
        } catch {
            if(created && File.Exists(exe)) File.Delete(exe);
            throw;
        }
    }
    static byte[] Request(string url,int limit) {
        try {return Fetch(url,limit);}
        catch(WebException ex) {
            using(var res=ex.Response as HttpWebResponse) {
                if(url==Latest && res!=null && res.StatusCode==HttpStatusCode.NotFound) return null;
                throw;
            }
        }
    }
    public static void Download() {
        using(var output=new StreamWriter(Console.OpenStandardOutput(),Encoding.ASCII)) {
            try {
                if(!InstalledHere()) throw new IOException();
                ServicePointManager.SecurityProtocol=SecurityProtocolType.Tls12;
                output.WriteLine(Check(Request,typeof(Updates).Assembly.GetName().Version,Cache));
            } catch(InvalidDataException) {output.WriteLine("INVALID");}
              catch {output.WriteLine("ERROR");}
        }
    }
    public static bool InstalledHere() {
        return AppDomain.CurrentDomain.BaseDirectory.TrimEnd('\\').Equals(AppPaths.Home,StringComparison.OrdinalIgnoreCase);
    }
    public static void StartChoice(string choice,string cache,Version current,Action<string> start) {
        Require(Matches(choice,Sem+" [0-9a-f]{32}"));
        string[] fields=choice.Split(' ');
        string path=AppPaths.Child(cache,fields[1]);
        string manifest=AppPaths.Child(path,Manifest);
        Require(new FileInfo(manifest).Length<=2048);
        var info=Parse(File.ReadAllBytes(manifest),null);
        Require(info.Target.ToString(3)==fields[0]);
        info.Verified(AppPaths.Child(path,Package),current,start);
    }
    // Ask Windows Attachment Services to apply the Internet-origin policy. It can
    // block or quarantine the file, so authenticate it again before shell launch.
    static void MarkDownload(string path) {
        var type=Type.GetTypeFromCLSID(new Guid("4125DD96-E03A-4103-8F70-E0597D803B9C"),true);
        var item=(Attachment)Activator.CreateInstance(type);
        try {
            item.SetLocalPath(path);
            item.SetSource(Base+Parse(File.ReadAllBytes(Path.Combine(Path.GetDirectoryName(path),Manifest)),null).Tag+"/"+Package);
            item.Save();
        } finally {Marshal.FinalReleaseComObject(item);}
    }
    public static void Launch() {
        Require(InstalledHere());
        string file=AppPaths.Child(AppPaths.Home,"update-choice.txt");
        string choice=File.ReadAllText(file);
        File.Delete(file);
        string path=null;
        Version current=typeof(Updates).Assembly.GetName().Version;
        StartChoice(choice,Cache,current,delegate(string verified) {path=verified;});
        MarkDownload(path);
        StartChoice(choice,Cache,current,delegate(string exe) {
            var psi=new ProcessStartInfo(exe,"/update "+Process.GetCurrentProcess().Id) {
                UseShellExecute=true,WorkingDirectory=Path.GetDirectoryName(exe)
            };
            using(var child=Process.Start(psi)) if(child==null) throw new IOException();
        });
    }
}
