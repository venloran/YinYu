<p align="center">
  <img src="app/src/main/res/drawable-nodpi/yinyu_icon.png" width="96" height="96" alt="音屿图标">
</p>

<h1 align="center">音屿 · YinYu</h1>

<p align="center">在 Android 手机上，把本地音乐和 WebDAV 曲库放进同一个播放器。</p>

<p align="center">
  Android 12 及以上 · v0.22.2 · Kotlin / Jetpack Compose / Media3
</p>

<p align="center">
  <a href="#快速上手">快速上手</a> ·
  <a href="#播放与歌词">播放与歌词</a> ·
  <a href="#离线缓存">离线缓存</a> ·
  <a href="#从源码构建">从源码构建</a> ·
  <a href="https://github.com/venloran/YinYu/issues">反馈问题</a>
</p>

音屿可以直接播放手机、NAS 或网盘里的音乐。你可以按拼音首字母找歌，点一句歌词跳到那一段，也可以在出门前把喜欢的歌曲固定到手机上，断网后继续听。

## 快速上手

第一次使用可以任选一种来源。需要自行生成安装包时，请先看[从源码构建](#从源码构建)。

### 本地音乐

1. 在首页选择「本地音乐」，点「扫描」，允许音屿读取设备中的音频。
2. 在列表中点一首歌开始播放。如果想排除较短的录音或提示音，可以在设置中开启「不扫描 60 秒以下的音频」，然后重新扫描。

### WebDAV 曲库

1. 打开「管理来源」→「添加 WebDAV」，填写服务地址和登录信息。建议使用 HTTPS。
2. 浏览并选择存放音乐的目录，保存来源，回到首页扫描。
3. 点选来源即可浏览歌曲。在「设置」→「首页默认来源」里，可以选择全部、首个 WebDAV 来源或指定来源。

支持用户名和密码、匿名、Bearer、Cookie 及自定义请求头。WebDAV 扫描识别 MP3、FLAC、M4A、AAC、OGG、Opus 和 WAV，实际播放能力取决于设备解码支持。

**大曲库首次扫描**只建立远端文件索引。点播时再按需读取文件中的标题、艺术家、专辑等信息，列表封面也按需加载。重新扫描会复用未变化文件的已读信息。支持同步令牌的服务器可以增量同步，扫描中断后可再次点「扫描」继续。

## 播放与歌词

| 想做什么 | 操作 |
| --- | --- |
| 快速找歌 | 搜索标题、艺术家、专辑、拼音或首字母，也可搜索已缓存的歌词。沿首页右侧字母栏滑动可以快速定位。 |
| 安排下一首 | 点歌曲右侧的「＋」。手动加入的歌曲优先播放，点底栏或播放页的队列图标可查看和切换。 |
| 查看歌曲详情 | 长按歌曲卡片，查看来源、编码、时长、采样率和文件路径等信息。 |
| 展开或收起播放页 | 点底部播放条或向上滑动。返回时，从页头、封面或封面周围的空白处向下滑动。 |
| 切换歌词与封面 | 轻点封面切换视图，长按查看大图。大图支持双击和双指缩放，点空白处关闭。 |
| 跳到某句歌词 | 点带时间戳的歌词即可跳转。手动滑动后，点「回到当前歌词」恢复自动跟随。 |
| 调整视觉效果 | 在设置中选择浅色、深色或跟随系统。播放页和歌词页可使用纯色背景，也可从封面取色。 |

音屿支持后台播放，记住播放位置及顺序播放、单曲循环或随机播放模式。队列会随播放自动补充，最多保留 100 首自动排入的歌曲。随机模式下点「上一首」可以回到刚听过的歌曲。

### 歌词从哪里来

优先使用手动指定或已缓存的歌词，再查找内嵌歌词和同名的 `.lrc` 文件。例如，`Song.flac` 的外挂歌词可以放在同一目录，命名为 `Song.lrc`。如果 Android 限制同目录访问，可从歌曲编辑页手动导入。

- 自动跟随时，第一行保留上一句，第二行突出显示当前句。原文和译文分行显示，可调整字号、粗细、对齐方式、翻译显示和时间偏移。
- 支持带时间戳的逐行歌词及部分增强型 LRC 逐词高亮。纯文本歌词没有时间信息，无法按句跳转。
- 设置中可以开启桌面悬浮歌词或通知歌词。悬浮歌词需要系统授权，锁屏显示取决于通知隐私设置。
- 使用雷鸟眼镜时，可开启「雷鸟眼镜歌词」，在雷鸟 Park 的「音屿歌词」中输入配对码。此仓库包含 Android 手机端。

## 离线缓存

| 缓存类型 | 保存方式 | 清理规则 |
| --- | --- | --- |
| 普通缓存 | 播放 WebDAV 歌曲时缓存已读取的片段 | 达到上限后优先清理最久未使用的内容 |
| 固定缓存 | 在歌曲菜单中点「固定」，下载完成后可整首离线播放 | 不参与普通缓存淘汰，可在「缓存」→「管理固定缓存」中取消固定 |
| 封面缩略图 | 保存在本机，重启后可复用 | 根据文件大小、修改时间或 ETag 等信息判断是否需要更新 |

普通和固定缓存默认各为 1 GiB，可分别调整为 256 MiB、512 MiB、1 GiB、2 GiB 或 4 GiB。应用新上限或清理普通缓存会停止当前播放。重新扫描发现远端文件已变化或消失时，会清理对应的过期固定缓存。

## 联网与文件安全

- **WebDAV** 连接使用你配置的服务器。密码、令牌等凭据通过 Android Keystore 加密保存在设备上。使用 HTTP 需要显式允许。移除来源会清除音屿中的对应记录和缓存，服务器文件会保留。
- **在线歌词** 在没有匹配的本地歌词时，音屿会尝试向 [LRCLIB](https://lrclib.net/) 发送歌名、艺术家及可用的专辑名和时长。手动在线搜索会发送输入的关键词。
- **歌曲编辑** 标题、艺术家、专辑、封面和导入的歌词可以仅保存在应用中。源文件写回限于大小已知且不超过 512 MiB 的 MP3 和 FLAC。本地写回需系统授权。WebDAV 写回会下载并校验文件，再上传临时文件并通过 `MOVE` 替换原件。不同服务器的替换行为有差异，建议先备份重要文件并用副本验证。

## 从源码构建

准备 JDK 17、Android SDK Platform 36 和 Build-Tools 35.0.0。可以用 Android Studio 打开项目根目录，也可以配置 `ANDROID_HOME` 后使用仓库自带的 Gradle Wrapper。首次构建需要联网下载依赖。

```bash
git clone https://github.com/venloran/YinYu.git
cd YinYu
```

**Windows PowerShell**

```powershell
.\gradlew.bat :app:assembleDebug
```

**macOS / Linux**

```bash
./gradlew :app:assembleDebug
```

调试安装包生成在 `app/build/outputs/apk/debug/app-debug.apk`。连接已开启 USB 调试的测试设备后，可以使用以下命令安装。

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### 项目结构

| 模块 | 职责 |
| --- | --- |
| [app](app/) | Compose 界面、Media3 播放服务、队列、缓存、歌词与歌曲编辑 |
| [core/data](core/data/) | Room 数据库、MediaStore 和 WebDAV 扫描、元数据读取 |
| [core/model](core/model/) | 多个模块共用的歌曲、来源等数据模型 |

构建工具版本为 Gradle 8.13、Android Gradle Plugin 8.13.2 和 Kotlin 2.2.21。需要运行设备端检查时，先用 `:app:assembleDebugAndroidTest` 构建[测试程序](app/src/androidTest/java/app/yinyu/TagWriterInstrumentation.kt)。例如，安装上面的调试包后，在 Windows 上可单独验证歌词布局。

```powershell
.\gradlew.bat :app:assembleDebugAndroidTest
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e check lyricsLayout app.yinyu.test/app.yinyu.TagWriterInstrumentation
```

## 反馈问题

欢迎在 [Issues](https://github.com/venloran/YinYu/issues) 提交问题。请附上音屿版本、Android 版本、设备型号、音乐来源、文件格式和复现步骤。分享截图或日志前，请遮盖私人目录、服务器地址、账号、Cookie 和令牌。
