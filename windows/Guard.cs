using System;
using System.IO;
using System.Threading;
using System.Threading.Tasks;

// A separate process owns the temporary defaults. Its only input is an inherited
// pipe. Closing the pipe (including a Python crash) or losing heartbeats restores
// the capture roles. The on-disk journal also covers a whole-process-tree crash.
public static class Guard {
    const string LockName=@"Local\PhoneMic.AudioGuard.2";

    public static int Serve(IAudio audio,string path,bool consent,TextReader input,TextWriter output,int timeout) {
        if(!consent) {output.WriteLine("DENIED");return 1;}
        var lease=new MicLease(audio,path,true);
        string result="OK";
        try {
            lease.Recover();
            CablePair pair=CablePair.Find(audio.Devices());
            if(pair==null) {output.WriteLine("MISSING");return 1;}
            output.WriteLine("READY "+pair.Render);
            bool active=false;
            while(true) {
                var read=Task.Factory.StartNew(()=>input.ReadLine());
                if(!read.Wait(timeout)) {result="TIMEOUT";break;}
                string command=read.Result;
                if(command==null || command=="STOP") break;
                if(command=="START" && !active) {
                    lease.Start(pair);
                    active=true;
                } else if(command=="PING" && active) {
                    if(!lease.Current(pair)) {result="CHANGED";break;}
                } else {result="FAILED";break;}
                output.WriteLine("OK");
            }
        } catch(Exception) {result="FAILED";}
        finally {
            try {lease.Recover();} catch(Exception) {result="RECOVER";}
        }
        try {output.WriteLine(result);} catch(IOException) {}
        return result=="OK" ? 0 : 1;
    }

    public static void Run() {
        using(var output=new StreamWriter(Console.OpenStandardOutput()) {AutoFlush=true})
        using(var input=new StreamReader(Console.OpenStandardInput())) {
            var here=AppDomain.CurrentDomain.BaseDirectory.TrimEnd('\\');
            bool consent=here.Equals(AppPaths.Home,StringComparison.OrdinalIgnoreCase) && AppPaths.Consented();
            if(!consent) {output.WriteLine("DENIED");Environment.ExitCode=1;return;}
            bool fresh;
            using(var mutex=new Mutex(true,LockName,out fresh)) {
                if(!fresh) {output.WriteLine("BUSY");return;}
                Environment.ExitCode=Serve(new Sound(),AppPaths.Journal,consent,input,output,7000);
            }
        }
    }
    public static void RecoverPending() {
        if(!AppPaths.Consented() || !File.Exists(AppPaths.Journal)) return;
        using(var mutex=new Mutex(false,LockName)) {
            try {
                if(!mutex.WaitOne(3000)) throw new IOException("正在恢复麦克风，请稍后再试。");
            } catch(AbandonedMutexException) {}
            try {new MicLease(new Sound(),AppPaths.Journal,true).Recover();}
            finally {mutex.ReleaseMutex();}
        }
    }
}
