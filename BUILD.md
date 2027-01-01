# 在 Windows x64 上构建 PhoneMic

在项目根目录打开 PowerShell。使用完整安装的 64 位 Python 3.12（含 Tcl/Tk）和 .NET Framework 4.x 的 64 位 C# 编译器。先创建本地输出目录，再按需准备下列依赖。

```powershell
New-Item -ItemType Directory -Force build, .tools
py -3.12 -m pip install qrcode==8.2
```

## Android 1.6.8

| 本地位置 | 内容 |
| --- | --- |
| `.tools/msjdk/jdk-17/bin/` | [JDK 17](https://learn.microsoft.com/java/openjdk/download)，文件夹名可为 jdk- 开头的其他名称 |
| `.tools/platform/android-35/android.jar` | [Android SDK](https://developer.android.com/studio) Platform 35 |
| `.tools/build/android-15/` | SDK Build Tools 35.0.0 整个目录，包含 aapt2.exe、zipalign.exe 和 lib |
| `.tools/zxing.jar` | [ZXing Core 3.5.3](https://central.sonatype.com/artifact/com.google.zxing/core/3.5.3) |
| `.tools/concentus.jar` | [Concentus](https://github.com/lostromb/concentus) Java 1.0.2 |

运行 `py -3.12 -X utf8 build.py`。根目录会生成未签名 APK。安装前需自行签名，自签名版本无法直接覆盖官方签名版本。

## Windows 1.6.2

准备 [libopus](https://opus-codec.org/) 的 x64 动态库放到 `.tools/opus.dll`，将 [VB-CABLE](https://vb-audio.com/Cable/) 原始驱动包放到 `.tools/vb-cable/VBCABLE_Driver_Pack46.zip`。构建脚本校验指定版本的驱动包，校验失败时请核对来源和版本。

```powershell
py -3.12 -X utf8 windows/build_windows.py
py -3.12 -B tests/cable_test.py
```

输出在 `build/pc-*/Setup.exe`。测试使用模拟驱动，无需安装。两端构建成功后，可检查本次生成的安装包和内嵌文件。

```powershell
$apk = Get-ChildItem -File *未签名*.apk | Sort-Object LastWriteTime -Descending | Select-Object -First 1
py -3.12 -B -X utf8 tests/check_distribution.py $apk.FullName
```

## 分发边界

- 上述步骤仅用于本地构建。维护者的 `release.py` 还需要 pywin32、cryptography 和项目外的签名凭据。普通构建不调用它。独立发行版应另行配置更新来源、公钥和签名流程。
- Android 的 [ZXing 与 Concentus 声明](android/assets/NOTICE.txt) 随应用打包。Windows 构建会嵌入 Python、Tcl/Tk、qrcode、libopus 和 VB-CABLE 等组件。源码包不含这些第三方运行库或驱动。重新分发安装包前，请单独核对各组件的许可及声明要求，尤其是 [VB-Audio 分发条款](https://vb-audio.com/Services/licensing.htm)。
- 提交代码前请逐项检查文件清单，避免加入工具、构建产物、配对记录、日志、录音和签名凭据。
