using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Threading;
using System.Windows.Forms;

public sealed class Setup : Form {
    readonly CheckBox consent=new CheckBox(), desktop=new CheckBox();
    readonly Button start=new Button(), close=new Button();
    readonly Label info=new Label(),status=new Label(),title=new Label(),driver=new Label();
    readonly Sound audio=new Sound();
    readonly Color ink=Color.FromArgb(16,54,69), green=Color.FromArgb(0,118,94);
    bool busy=false,done=false;
    bool canLaunch;
    readonly bool reuseShown;
    void Add(Control control,int x,int y,int w,int h,string text) {
        control.SetBounds(x,y,w,h);
        control.Text=text;
        control.ForeColor=ink;
        Controls.Add(control);
    }
    void TextLine(int y,int size,string text,Color color,bool bold) {
        var label=size==26?title:new Label();
        Add(label,32,y,522,38,text);
        label.Font=new Font(Font.FontFamily,size,bold?FontStyle.Bold:FontStyle.Regular,GraphicsUnit.Pixel);
        label.ForeColor=color;
    }
    void Web(int x,int w,string text,string url) {
        var link=new LinkLabel();
        Add(link,x,310,w,26,text);
        link.LinkColor=green;
        link.LinkClicked+=delegate {
            try {
                if(url==null) {
                    using(var dialog=new Form {Text="VB-CABLE · 许可原文",Size=new Size(580,500),StartPosition=FormStartPosition.CenterParent}) {
                        dialog.Controls.Add(new TextBox {Multiline=true,ReadOnly=true,ScrollBars=ScrollBars.Vertical,
                            Dock=DockStyle.Fill,Text=Payload.License()});
                        dialog.ShowDialog(this);
                    }
                } else Process.Start(new ProcessStartInfo(url){UseShellExecute=true});
            } catch(Exception ex) {MessageBox.Show(this,ex.Message,"手机麦克风");}
        };
    }
    public Setup(bool present) {
        reuseShown=present;
        SuspendLayout();
        AutoScaleMode=AutoScaleMode.None;
        ClientSize=new Size(586,513);
        Font=new Font("Microsoft YaHei UI",15,FontStyle.Regular,GraphicsUnit.Pixel);
        FormBorderStyle=FormBorderStyle.FixedSingle;
        MaximizeBox=false;
        string version=typeof(Setup).Assembly.GetName().Version.ToString(3);
        Text="手机麦克风  ·  安装向导  "+version;
        StartPosition=FormStartPosition.CenterScreen;
        Icon=Icon.ExtractAssociatedIcon(typeof(Setup).Assembly.Location);
        BackColor=Color.FromArgb(241,247,247);
        TextLine(22,13,"PHONE MIC    /    蓝牙直连    ·    "+version,green,true);
        TextLine(48,26,"安装电脑接收端",ink,true);
        Add(desktop,34,93,514,29,"在桌面创建快捷方式（也可从开始菜单打开）");
        desktop.Checked=true;
        Add(driver,32,137,522,29,present?"已找到 VB-CABLE 基础版，直接复用":"将同时安装 VB-Audio 官方 VB-CABLE 基础版");
        driver.ForeColor=green;
        driver.Font=new Font(Font,FontStyle.Bold);
        Add(info,32,169,522,105,present?
            "已包含运行环境，无需另装驱动。卸载接收端会保留共享驱动。\n收到手机音频后，临时切换默认录音和通话麦克风。\n停止、断线或退出时恢复原输入，保留你中途的新选择。\n接收时不会切换扬声器。":
            "请确认 Windows 管理员提示。装好后请自行重启，不会自动重启。\n若安装导致默认设备改到虚拟线，将恢复原来的播放和录音设备。\n收到手机音频后，临时切换默认录音和通话麦克风。\n停止、断线或退出时恢复原输入，保留你中途的新选择。");
        Add(new Label(),32,281,522,24,"VB-CABLE 由 VB-Audio 提供，是捐赠软件，欢迎自愿支持作者。");
        Web(33,158,"www.vb-cable.com","https://www.vb-cable.com/");
        Web(206,120,"许可原文",null);
        Web(349,200,"捐赠与许可说明","https://vb-audio.com/Services/licensing.htm");
        Add(consent,34,351,524,32,"我同意上述安装、默认设备保护和临时切换，并接受驱动许可");
        consent.Checked=false;
        consent.CheckedChanged+=delegate {
            start.Enabled=consent.Checked && !busy;
            start.BackColor=consent.Checked?green:Color.FromArgb(215,227,227);
        };
        Add(status,32,392,522,49,"空闲时从 GitHub 检查并下载新版，等你确认才安装。离线可用。");
        status.ForeColor=green;
        Add(close,33,446,110,43,"取消");
        Add(start,318,446,233,43,present?"安装接收端":"安装接收端和驱动");
        close.FlatStyle=start.FlatStyle=FlatStyle.Flat;
        start.Enabled=false;
        start.BackColor=Color.FromArgb(215,227,227);
        start.ForeColor=Color.White;
        start.FlatAppearance.BorderSize=0;
        close.Click+=delegate{Close();};
        start.Click+=delegate{Begin();};
        FormClosing+=delegate(object sender,FormClosingEventArgs e){if(busy) e.Cancel=true;};
        ResumeLayout();
    }
    void InstallDriver() {
        status.Text="正在安装官方驱动，请留意 Windows 管理员提示…";Refresh();
        string dir=Path.Combine(Path.GetTempPath(),"PhoneMic-Cable-"+Guid.NewGuid().ToString("N"));
        var exe=Payload.PrepareDriver(dir);
        if(audio.Installed()) return;
        var psi=new ProcessStartInfo(exe,"-i -h"){WorkingDirectory=dir,UseShellExecute=true,Verb="runas"};
        using(var p=Process.Start(psi)) {
            if(p==null) throw new IOException("未能打开驱动安装程序。");
            while(!p.WaitForExit(100)) Application.DoEvents();
            // Verify that the hardware actually appeared, including after a delayed install.
            for(int i=0;i<100;i++) {
                Application.DoEvents();
                Thread.Sleep(125);
                if(i>=15 && CablePair.Find(audio.Devices())!=null) break;
            }
            if(!audio.Installed()) throw new IOException("驱动未装好（返回码 "+p.ExitCode+"）。请先重启，再运行本安装程序。");
        }
    }
    public void Finish(bool added,bool ready) {
        done=true;
        canLaunch=!added && ready;
        title.Text=canLaunch?"电脑端已就绪":"已安装，请自行重启电脑";
        driver.Text=added?"已安装 VB-CABLE 基础版":"已复用 VB-CABLE 基础版";
        info.Text=canLaunch?
            "两端打开蓝牙，用安卓 App 扫电脑上的二维码。\n点「开始收音」，核对首次配对码，并在电脑上允许接收。\n收到音频后自动切换麦克风，停止时自动恢复。":
            "请保存工作，手动重启后，从开始菜单打开「手机麦克风」。\n两端打开蓝牙，用安卓 App 扫码，点「开始收音」。\n核对首次配对码，并在电脑上允许接收。";
        status.Text=canLaunch?"关窗会收进右下角托盘，右键可退出。需要手机触发语音输入时，请在电脑端设置快捷键。":
            (added?"厂商要求新装驱动后重启。点击「完成」不会重启电脑。":"驱动暂未就绪，未重复安装。重启后若仍有提示，请检查驱动是否被禁用。");
        start.Text=canLaunch?"打开手机麦克风":"完成";
        close.Text="关闭";
        close.Visible=canLaunch;
    }
    void Begin() {
        if(busy || !consent.Checked) return;
        if(done) {
            try {
                if(canLaunch) Process.Start(new ProcessStartInfo(AppPaths.App){UseShellExecute=false,WorkingDirectory=AppPaths.Home});
                Close();
            } catch(Exception ex) {MessageBox.Show(this,ex.Message,"启动失败");}
            return;
        }
        busy=true;
        desktop.Enabled=consent.Enabled=start.Enabled=close.Enabled=false;
        try {
            status.Text="正在检查电脑接收端…"; Refresh();
            bool fresh;
            using(var mutex=new Mutex(true,AppPaths.LockName,out fresh)) {
                if(!fresh) throw new IOException("接收端正在运行。请右键点击托盘图标，选「退出手机麦克风」后重试。旧版请直接关闭接收窗口。");
                Payload.CheckVersion(false);
                if(reuseShown && !audio.Installed())
                    throw new IOException("检测到驱动状态已改变，请重新打开向导确认安装。");
                Guard.RecoverPending();
                bool added=DriverInstall.Run(consent.Checked,audio,InstallDriver,delegate {
                    status.Text="正在安装电脑接收端…";Refresh();
                    Payload.Register(desktop.Checked);
                });
                Finish(added,CablePair.Find(audio.Devices())!=null);
            }
        } catch(System.ComponentModel.Win32Exception ex) {
            status.Text=ex.NativeErrorCode==1223?"已取消管理员授权，安装未完成。可直接重试。":ex.Message;
        } catch(Exception ex) {
            status.Text="安装未完成，请查看提示。";
            MessageBox.Show(this,ex.Message,"手机麦克风");
        } finally {
            busy=false;close.Enabled=start.Enabled=true;
            desktop.Enabled=consent.Enabled=!done;
            if(!done) start.Text="重试安装";
        }
    }
    [STAThread] public static void Main(string[] args) {
        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);
        if(Environment.OSVersion.Version.Build<17763 || !Environment.Is64BitOperatingSystem) {
            MessageBox.Show("请使用 Windows 10 1809 或更高版本的 64 位电脑。","手机麦克风");return;
        }
        if(args.Length==2 && args[0]=="/update") {
            ApplyUpdate(args[1]);
            return;
        }
        try {Application.Run(new Setup(new Sound().Installed()));}
        catch(Exception ex){MessageBox.Show(ex.Message,"手机麦克风");}
    }
    static void ApplyUpdate(string parent) {
        bool restart=false;
        try {
            int id;
            if(!int.TryParse(parent,out id) || id<=0) return;
            try {
                using(var p=Process.GetProcessById(id)) {
                    if(!p.WaitForExit(12000)) throw new IOException("原版本尚未退出。");
                }
            } catch(ArgumentException) {} // Parent already exited.
            bool fresh;
            using(var mutex=new Mutex(true,AppPaths.LockName,out fresh)) {
                if(!fresh) throw new IOException("接收端正在运行，已取消更新。");
                restart=true;
                Payload.Upgrade();
            }
        } catch(Exception ex) {
            MessageBox.Show("更新未完成，保留原版本。\n"+ex.Message,"手机麦克风");
        }
        if(restart && File.Exists(AppPaths.App)) {
            try { Process.Start(new ProcessStartInfo(AppPaths.App){UseShellExecute=false,WorkingDirectory=AppPaths.Home}); }
            catch { MessageBox.Show("请从开始菜单重新打开手机麦克风。","手机麦克风"); }
        }
    }
}
