# PhoneMic · 手机麦克风

把安卓手机变成 Windows 电脑的麦克风。音频通过经典蓝牙直传，两端无需连同一个 Wi-Fi。手机锁屏后也能继续收音。

[下载 Android 和 Windows 安装包](https://github.com/liukunpeng0316/PhoneMic-Releases/releases/latest) · [从源码构建](BUILD.md) · [MIT 许可](LICENSE)

<p>
  <img src="docs/ready.png" width="260" alt="手机已记住电脑，轻点开始收音">
  <img src="docs/live.png" width="260" alt="收音中，显示实时波形、音量和语音输入按钮">
</p>

## 第一次连接

1. 在 Windows x64 上安装接收端，阅读驱动许可和默认麦克风切换说明。打开电脑蓝牙，启动 PhoneMic。
2. 在 Android 8.0 或更高版本安装 APK。打开蓝牙，允许扫码和收音所需权限，用手机扫描电脑接收端的二维码。
3. 点「开始收音」，核对系统配对码，在电脑上允许接收。手机出现实时波形后，在电脑应用里选择系统默认麦克风。如果应用固定了输入设备，手动选 VB-CABLE 的录音端。
4. 点「停止收音」结束。断开时电脑会尝试恢复原来的输入设备。下次打开手机端，直接点「开始收音」即可。

手机上的「语音输入」按钮可以触发电脑端快捷键。语音识别由你选择的电脑软件完成，是否联网取决于该软件。

## 隐私与更新

- 扫码用于识别电脑。二维码含电脑蓝牙地址，请勿公开分享。两端会在本机记住连接信息，重新连接需要手动开始。
- 正常传声时，PhoneMic 通过蓝牙发送音频，不将音频保存为录音文件。网络不可用时仍可收音。
- 检查更新会通过 HTTPS 访问 GitHub。正式版本由独立的 [PhoneMic-Releases](https://github.com/liukunpeng0316/PhoneMic-Releases) 仓库分发。此源码包含验证更新的公钥。

## 代码导览

| 位置 | 用途 |
| --- | --- |
| `android/` | 扫码、配对、麦克风采集、Opus 编码和手机界面 |
| `receiver.py`、`bt.py`、`jitter.py` | 接收蓝牙音频，缓冲传输时的时间波动 |
| `desktop.py`、`tray.py`、`cable.py` | 电脑界面、托盘与虚拟音频设备输出 |
| `windows/` | 安装、启动、设备切换与恢复、更新校验 |
| `tests/` | 模拟音频输出测试、构建产物检查 |

本次源码对应 Android 1.6.8 和 Windows 1.6.2。PhoneMic 自有代码采用 MIT 许可，第三方组件保留各自许可，详见[依赖说明](BUILD.md)。
