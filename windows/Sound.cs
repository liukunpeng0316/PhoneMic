using Microsoft.Win32;
using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;

[ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")]
class EndpointEnumerator {}
[ComImport, Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IEndpoints {
    void EnumAudioEndpoints(int direction,uint state,out IDevices devices);
    [PreserveSig] int GetDefaultAudioEndpoint(int direction,int role,out IEndpoint device);
}
[ComImport, Guid("0BD7A1BE-7A1A-44DB-8397-CC5392387B5E"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IDevices {
    void GetCount(out uint count);
    void Item(uint index,out IEndpoint device);
}
[ComImport, Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IEndpoint {
    void Activate();
    void OpenPropertyStore();
    [return:MarshalAs(UnmanagedType.LPWStr)] string GetId();
}
[ComImport, Guid("870AF99C-171D-4F9E-AF0D-E63DF40C2BC9")]
class AudioPolicy {}
[ComImport, Guid("F8679F50-850A-41CF-9C72-430F290290C8"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IPolicy {
    void GetMixFormat(); void GetDeviceFormat(); void ResetDeviceFormat(); void SetDeviceFormat();
    void GetProcessingPeriod(); void SetProcessingPeriod(); void GetShareMode(); void SetShareMode();
    void GetPropertyValue(); void SetPropertyValue();
    [PreserveSig] int SetDefaultEndpoint([MarshalAs(UnmanagedType.LPWStr)] string id,int role);
}

public class Device {
    public string Id, Instance, Name, Adapter, Hardware;
    public int Flow, Form;
    public bool Basic {
        get {
            return !String.IsNullOrEmpty(Instance) &&
                String.Equals(Hardware,"VBAudioVACWDM",StringComparison.OrdinalIgnoreCase) &&
                String.Equals(Adapter,"VB-Audio Virtual Cable",StringComparison.OrdinalIgnoreCase);
        }
    }
    public bool StandardRender {
        // Pack 46 also exposes a "CABLE In 16ch" line connector on this adapter.
        get { return Flow==0 && Basic && (Form==1 || (Form<0 && Name=="CABLE Input")); }
    }
}

public class CablePair {
    public string Render,Capture;
    public static CablePair Find(Device[] devices) {
        var matches=(from r in devices where r.StandardRender
                     from c in devices where c.Flow==1 && c.Basic && c.Instance==r.Instance
                     select new CablePair {Render=r.Id,Capture=c.Id}).ToArray();
        return matches.Length==1 ? matches[0] : null;
    }
}

public interface IAudio {
    Device[] Devices();
    string[] Snapshot();
    bool Installed();
    void SetDefault(int index,string id);
}

public sealed class Sound : IAudio {
    const string Root=@"SOFTWARE\Microsoft\Windows\CurrentVersion\MMDevices\Audio\";
    const string EnumRoot=@"SYSTEM\CurrentControlSet\Enum\";
    [DllImport("cfgmgr32.dll",CharSet=CharSet.Unicode)]
    static extern uint CM_Locate_DevNodeW(out uint node,string instance,uint flags);

    static bool Present(string instance) {
        uint node;
        if(CM_Locate_DevNodeW(out node,instance,0)!=0) return false;
        using(var key=Registry.LocalMachine.OpenSubKey(EnumRoot+instance)) {
            if(key==null) return false;
            var ids=key.GetValue("HardwareID") as string[];
            return ids!=null && ids.Contains("VBAudioVACWDM",StringComparer.OrdinalIgnoreCase);
        }
    }
    static Device Read(string id,int flow) {
        var d=new Device {Id=id,Flow=flow,Form=-1};
        string path=Root+(flow==0?"Render":"Capture")+@"\"+id.Substring(id.LastIndexOf('.')+1)+@"\Properties";
        using(var p=Registry.LocalMachine.OpenSubKey(path)) {
            if(p==null) return d;
            d.Name=p.GetValue("{a45c254e-df1c-4efd-8020-67d146a850e0},2") as string;
            d.Adapter=p.GetValue("{b3f8fa53-0004-438e-9003-51a46e139bfc},6") as string;
            d.Instance=p.GetValue("{b3f8fa53-0004-438e-9003-51a46e139bfc},2") as string;
            d.Hardware=p.GetValue("{a8b865dd-2e3d-4094-ad97-e593a70c75d6},8") as string;
            d.Form=(int)p.GetValue("{1da5d803-d492-4edd-8c23-e0c0ffee7f0e},0",-1);
            if(String.IsNullOrEmpty(d.Hardware) && d.Instance!=null &&
               d.Instance.StartsWith(@"{1}.ROOT\MEDIA\",StringComparison.OrdinalIgnoreCase) &&
               Present(d.Instance.Substring(4))) d.Hardware="VBAudioVACWDM";
        }
        return d;
    }
    public Device[] Devices() {
        var list=new List<Device>();
        var ep=(IEndpoints)new EndpointEnumerator();
        try {
            for(int flow=0;flow<2;flow++) {
                IDevices coll;
                ep.EnumAudioEndpoints(flow,1,out coll);
                try {
                    uint count;
                    coll.GetCount(out count);
                    for(uint n=0;n<count;n++) {
                        IEndpoint dev;
                        coll.Item(n,out dev);
                        try {list.Add(Read(dev.GetId(),flow));} finally {Marshal.ReleaseComObject(dev);}
                    }
                } finally {Marshal.ReleaseComObject(coll);}
            }
        } finally {Marshal.ReleaseComObject(ep);}
        return list.ToArray();
    }
    public string[] Snapshot() {
        string[] result=new string[6];
        var ep=(IEndpoints)new EndpointEnumerator();
        try {
            for(int i=0;i<6;i++) {
                IEndpoint dev;
                int hr=ep.GetDefaultAudioEndpoint(i/3,i%3,out dev);
                if(hr==unchecked((int)0x80070490)) continue;
                Marshal.ThrowExceptionForHR(hr);
                try {result[i]=dev.GetId();} finally {Marshal.ReleaseComObject(dev);}
            }
        } finally {Marshal.ReleaseComObject(ep);}
        return result;
    }
    public bool Installed() {
        // The official uninstaller can leave a STOPPED VBAudioVACMME service.
        // A service key or a cached endpoint alone never proves device presence.
        if(Devices().Any(d=>d.Basic)) return true;
        const string media=@"ROOT\MEDIA\";
        using(var k=Registry.LocalMachine.OpenSubKey(EnumRoot+media))
            return k!=null && k.GetSubKeyNames().Any(name=>Present(media+name));
    }
    public void SetDefault(int index,string id) {
        if(index<0 || index>=6 || !Devices().Any(d=>d.Id==id && d.Flow==index/3))
            throw new IOException("原来的声音设备暂不可用。");
        IPolicy policy=(IPolicy)new AudioPolicy();
        try {Marshal.ThrowExceptionForHR(policy.SetDefaultEndpoint(id,index%3));}
        finally {Marshal.ReleaseComObject(policy);}
    }
}
