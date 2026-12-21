# 心语鉴 · Xinyu Guard

**[下载心语鉴 2.4 安卓安装包（APK，约 122 MB）](https://github.com/3181009272a-hash/xinyu-guard/releases/download/v2.4/Xinyu-2.4-Android.apk)** · [查看版本说明与校验值](https://github.com/3181009272a-hash/xinyu-guard/releases/tag/v2.4)

手机用户可直接下载安装。页面中的 Source code 压缩包供开发者使用。

一款面向相亲聊天场景的 Android 应用。可以从聊天截图、现场录音或音频文件中提取对话，核对后再选择是否交给 AI 分析。报告列出需要留意的原文、判断依据和可供参考的回复。

**版本 2.4** · Android 8.0 及以上 · 中文界面

<img src="docs/home.png" width="300" alt="心语鉴首页，包含聊天截图、语音输入和导入音频三个入口">

## 功能与隐私

| 功能 | 处理方式 |
| --- | --- |
| 长截图识别 | 本机分段识字，按顺序合并，并根据位置去掉重叠文字 |
| 音频转文字 | 本机识别普通话录音，支持导入文件、查看进度和取消 |
| AI 分析 | 确认后发送输入框中的文字及仍附加的普通截图，原始音频不会随请求发送 |
| 历史记录 | 可关闭本机保存，已保存的报告可在历史页面中删除 |

识别结果可能有误，请核对原话、说话人及上下文。发送前请移除姓名、电话、头像等个人信息。AI 的判断仅供参考。

## 构建

使用 Android Studio 打开含 `settings.gradle` 的项目目录。构建使用 JDK 21、Android SDK Platform 36、Gradle 9.3.1 和 Android Gradle Plugin 9.1.0，应用包名为 `cn.xinyu.guard`。

不配置 API 密钥也能进行本机截图识字、录音和音频转写。使用在线分析时，请在本地用户级 Gradle 属性文件或构建进程环境变量中设置 `DEEPSEEK_API_KEY`。请勿将密钥写入仓库。构建时注入的密钥可从安装包中提取，请勿公开分发包含私人密钥的安装包。面向公众的服务建议通过后端代理调用 AI。

首次构建会下载并校验 [中文模型](https://alphacephei.com/vosk/models/vosk-model-small-cn-0.22.zip) 与 [Vosk Android 识别库](https://repo.maven.apache.org/maven2/com/alphacephei/vosk-android/0.3.47/vosk-android-0.3.47.aar)，安装后可离线转写。如果下载受限，也可分别保存到 `app/.speech/assets/cn.zip` 和 `app/.speech/libs/vosk.aar`，校验值见 `app/speech.gradle`。

在 Windows PowerShell 中运行以下命令。JDK 应已加入 PATH，Android SDK 使用默认安装路径。

```powershell
$env:JAVA_HOME = Split-Path (Split-Path (Get-Command javac).Source)
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat :app:assembleDebug
```

macOS 或 Linux 配置 JDK 和 Android SDK 后可运行 `./gradlew :app:assembleDebug`。

调试安装包位于 `app/build/outputs/apk/debug/app-debug.apk`。仓库不含原版签名文件，使用不同签名构建的 APK 无法直接覆盖已安装的正式版本。

## 运行方式

* Java 宿主加载 APK 内置 HTML、CSS、JavaScript 和字体，无需托管网页。截图和语音均通过 Android 系统接口选择或授权。
* 首页「导入音频」使用系统文件选择器读单个音频文件，直接走本机普通话模型，不申请麦克风权限。支持手机媒体框架可解码的 MP3、M4A、AAC、WAV 等录音。若文件来自云盘且无法打开，请先下载到手机。选择录音文件不受实时录音 60 秒的限制，转写过程中可取消。应用不另存音频，不上传声音，不自动区分说话人。
* 「语音输入」用于现场录音，等待显示「正在听」后开始讲话，再点一次结束，最长 60 秒。语音和文件转写复用 Vosk 0.3.47、vosk-model-small-cn-0.22 和 JNA 5.13.0（Apache 2.0）。
* 每次可选 1 至 5 张截图。高度超过宽度的 3 倍或超过 4800 像素时标记为长图。本次输入含长图时，按添加顺序在本机分段识别整批图片，成功后移除图片、追加文字。取消或识别失败保留已选图片。普通截图仍可直接确认发送给 AI，或点击「仅提取文字」在本机识别。
* 本地识字使用内置 ML Kit 中文模型。常见非交错 8 位 RGB / RGBA 长 PNG 使用 PNGJ 2.1.0（Apache 2.0）逐行解码，其他格式使用系统分区解码器。长图缩略图只取顶部。导入尺寸保护范围为宽 48–16384、高 48–400000 像素且总像素不超过 3.2 亿，仍受设备解码能力与内存限制。
* 请核对文字和说话人，特别是低采样率录音、人声重叠或模糊截图。单次 AI 解析上限为 24000 字，超出会保留已提取的文字供分批整理。点击确认发送后，输入框内容及仍附加的普通截图才会传给 AI。请先遮挡个人信息。
* 在线分析使用 DeepSeek，模型配置见 `DeepSeek.java`。
* 报告与对话文字保存于应用私有 SharedPreferences，可在「我的」关闭后续保存，在「历史」删除已保存的内容。应用不归档所选截图或录音。AI 判断仅供参考。

## 主要文件

* Main.java 负责 WebView、语音识别、选图、本机记录及版本迁移。
* AudioFile.java 负责音轨选择、分段解码和转写，SpeechPcm.java 负责多声道混合与 16 kHz 转换。
* ChatImage.java 负责缩略图与普通截图的发送分片。Screenshot.java、PngBands.java 负责按区域读取图片。
* ChatOcr.java 负责本机分段识别、跨分段去重和文本排序。
* DeepSeek.java 负责模型调用与报告解析。
* app/src/main/assets 目录包含界面和 Noto Serif SC 字体子集，授权见 OFL.txt。
