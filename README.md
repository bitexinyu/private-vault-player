# 夜匣（YEXIA）· 阶段 2.3（stage2.3）

应用中文名：**夜匣**。当前版本：`versionCode 6`，`versionName 0.4.0-stage2.3`。  
单模块 Android 工程（只有 `:app`），包名 `com.privatevault.player`，`minSdk 26`，`compileSdk / targetSdk 36`。

> GitHub：https://github.com/bitexinyu/private-vault-player ｜ 许可证：MIT

## 项目定位

夜匣不是“隐藏文件”的相册，也不是通用视频播放器。它是一个**本地优先的加密媒体保险库**：

- 文件不离开设备：应用 Manifest 主动移除 `INTERNET` / `ACCESS_NETWORK_STATE` / `ACCESS_WIFI_STATE`，没有云同步、账号或统计；
- 真加密：媒体、缩略图、字幕和 Room 数据库都加密；每个媒体独立密钥，1 MiB 分块 AES-256-GCM；
- 能播放：视频不是整文件解密到临时目录，而是通过 `VaultDataSource` 边解密边读，支持随机 seek、后台播放和通知/锁屏控制；
- 能管理：导入、导出、重命名、删除、播放进度；删除原件前先核验入库，Android 11+ 走系统删除授权；
- 能容错：对部分旧 MP4 的 ADTS-in-MP4 音频封装做兼容拆帧，普通 MP4 直通。

一句话：**它试图把“隐私保险库”和“真正可用的媒体播放器”同时做完，而不是二选一。**

**状态：** 这是一套可运行、可构建的单模块 Android 工程，不是 UI 原型或框架；核心播放链路已在 Redmi K70 真机验证，JVM 单元测试 85/85 通过。

## 视频无法播放问题：已解决

**旧视频打开后从头一直缓冲、拖到末尾附近才能播放的问题已经修复。**

- 根因：部分旧 MP4 的 `mp4a` 音频样本实际存放 ADTS AAC，且一个样本打包多帧；Media3 默认按普通 AAC 处理，音频解码器无法就绪。
- 修复：新增 `AdtsNormalizingMp4Extractor`，把打包样本拆成单帧 AAC、重算时间戳、处理首个 `Lavc` 元数据帧和尾部不足样本；普通 AAC 直通。
- 真机验证（Redmi K70 / Android 16）：从头播放、暂停/继续、拖动、结尾自动连播、切换、后台播放均通过；JVM 单元测试 85/85。
- 参考 APK：[GitHub Releases](https://github.com/bitexinyu/private-vault-player/releases/tag/v0.4.0-stage2.3-video-fix)（**debug 签名，仅供验证/参考，不适合作为唯一敏感数据的正式包；不能覆盖手机上签名不同的旧版**）。

## 与常见方案的区别

| 维度 | 常见私密相册 / 播放器 | 夜匣 |
|---|---|---|
| 网络 | 可能带云同步、账号、统计 | 不申请网络权限，完全本地 |
| 加密范围 | 隐藏文件，或只加密媒体文件 | 媒体 + 缩略图 + 字幕 + SQLCipher 数据库 |
| 播放 | 整文件解密到临时文件，或只支持小文件 | 分块解密、边读边播，支持 seek/后台 |
| 导入 | 复制一份，原件处理含糊 | 核验入库后才删原件；二次确认 + MediaStore 授权 |
| 播放兼容 | 严格按标准 MP4 解析 | 额外处理 ADTS-in-MP4 异常音频 |
| 可审计性 | 闭源/依赖云 | 单模块 Android 工程，源码可审计 |

**适合：** 想把私人照片/视频放在本机、要求不联网、又不想牺牲视频播放体验的人；想研究 Android 本地加密媒体存储的开发者。

**不适合：** 需要云同步/多设备同步、在线流媒体、社交分享，或者希望“一键无脑导入所有格式”的场景。

当前版本有意不做：云同步、导入断点续跑、`.vault` 备份、画中画、文件夹/标签/收藏管理；这些不是遗漏，而是阶段 2.3 的边界。

## 先看哪里

- 想判断能不能用：看下面的“安装与升级”“自己构建”；
- 想看加密是否可信：`app/src/main/java/com/privatevault/player/crypto/`；
- 想看视频为什么能边解密边播：`player/VaultDataSource.kt`、`player/AdtsNormalizingMp4Extractor.kt`；
- 想看导入/导出/删除原件的安全边界：`transfer/ImportManager.kt`、`transfer/OriginalDeleter.kt`；
- 想看数据库和密钥生命周期：`storage/VaultDatabaseHolder.kt`、`storage/VaultSessionManager.kt`。

阶段 2 在阶段 1.1 的 PIN / 生物识别解锁与隐私基线之上，新增了：

- 分块 AES-256-GCM 加密存储（每文件独立密钥，每块 1 MiB、随机 nonce，AAD 绑定头、块序号、末块标记）
- SQLCipher + Room 加密数据库（媒体、文件夹、标签、字幕、播放列表、播放进度、传输任务、设置）
- 加密缩略图与加密 UTF-8 字幕；缩略图只在内存中解密并进入 LRU 缓存
- SAF 多选与文件夹导入前台服务（进度、取消、结果汇总；删除原文件需两次确认）
- 私密相册网格（分页、时长角标、搜索、四种排序、文件夹、标签、收藏、多选批量操作）
- 底部「相册 / 安全」双入口；安全页保留「立即锁定」、生物识别开关与安全状态

阶段 2.1（stage2fix）修补内容：
- SAF 文件/文件夹选择器改为受控一次性自动锁定豁免（3 分钟超时、无回调返回即锁定），
  选择器与删除确认状态迁入 ViewModel，Activity 级注册 launcher；修复选择器返回被锁定打断的问题
- 新增 SQLCipher + Room Android 仪器化测试（开库/读写/错误口令/加密文件头/关闭重开），需真机运行
- 字幕按“同目录 + 同主文件名”配对，歧义跳过；取消导入后禁止继续删除来源；缩略图生成可取消
- 数据库异常统一为安全提示，不再静默空相册；锁定后清理敏感 UI 状态；新增 dataSync onTimeout 处理
- 版本号升至 versionCode 4（包名、签名与加密参数不变）

阶段 2.2（stage2.2）核心体验修补：
- 全屏图片浏览器：点击图片直接查看，左右滑动切换，双指缩放/双击放大/拖动，旋转，导出，删除；
  相册默认点击打开查看器，多选通过顶部「多选」按钮明确进入
- 视频播放器：Media3 ExoPlayer + MediaSessionService 后台播放；播放/暂停、进度拖动、
  上一个/下一个、横屏全屏、音量/亮度手势、播放进度记忆、通知与锁屏媒体控制、退出清理
- 新增「全部 / 图片 / 视频」分类筛选；导入按已知扩展名优先识别真实媒体类型
- 新增 SAF 导出（ACTION_CREATE_DOCUMENT）：流式解密写出，用户选择目标位置，失败不破坏原文件
- PIN 解锁性能优化：跳过无意义的 Keystore 写入、缓存 Keystore 句柄、后台预加载 SQLCipher、
  解锁后生物识别可用性查询移出关键路径、增加分段 `VaultPerf` 日志（不缓存 PIN/密钥、不降低 KDF 参数）
- 版本号升至 versionCode 6（包名、签名与加密参数不变）

阶段 2.3（stage2.3）最终体验修补（只做“私人媒体文件夹”必需的功能）：
- 视频播放重写连接方式：不再用 MediaController 跨进程下发媒体；界面与服务共享同一个 ExoPlayer
  （`PlaybackHolder`），媒体源显式用 `ProgressiveMediaSource` 构建，所有播放调用包 try/catch，
  修复“点击视频整个应用闪退”（详见 `docs/视频闪退根因分析.md`）
- `VaultDataSource` 按 ExoPlayer DataSource 契约实现长度告知与剩余长度裁剪，修复越界读取导致的播放失败
- 图片查看器 / 视频播放器新增「内容」菜单：重命名、删除（真正删除加密文件与记录）
- 导入改为“真移动”：只有对应媒体加密入库且核验通过后才删除原件；Android 11+ MediaStore 原件走
  `MediaStore.createDeleteRequest` 系统弹窗授权；用户拒绝或删除失败时明确提示“已导入，但原文件仍保留在普通相册”，
  只有全部选中原件删除成功才显示“移动完成”
- 主界面精简为单层：顶部导入 / 多选 / 锁定，全部·图片·视频分类，排序，缩略图网格，视频角标；
  移除搜索、文件夹、标签、收藏等非必需入口；普通点击直接打开媒体，多选需显式点「多选」
- 新增 debug-only 诊断日志 `YexiaDiag`（只记录事件名与异常类型，不记录文件名/路径/密钥）

### 视频缓冲补充修复（2026-12-26）

- 修复部分旧视频“从头一直缓冲、拖到末尾附近才能播放”：这些 MP4 的 `mp4a` 音频样本实际存放 ADTS AAC，且一个样本打包多帧；新增 `AdtsNormalizingMp4Extractor` 在进入解码器前拆成单帧 AAC，并转发 `durationUs`、处理首帧 `Lavc` 元数据与尾部不足样本。
- 普通 AAC 视频保持直通，不改加密格式、不改数据库、不重写旧视频。
- 播放位置距结尾 5 秒内按已播完处理，避免打开后直接落到末尾并自动切换。
- 详细说明见 `docs/视频缓冲根因与修复.md`。

按已确认范围仍未实现：导入断点续跑、`.vault` 备份、画中画、文件夹/标签/收藏等管理功能。
`dataSync` 超时由 `TransferService.onTimeout` 处理。

## 一、安装与升级

从源码构建的 APK 使用本机调试签名，支持 Android 8.0+。当前 `versionCode` 为 6。

1. 先按本文“自己构建”编译 APK。
2. 如果手机上安装的是其他签名版本（包括厂商/个人签名），调试签名不能直接覆盖，需要重新签名或备份后卸载重装。
3. 覆盖安装前请先导出/备份保险库数据；卸载重装会清空保险库数据。
4. 安装后打开应用，解锁进入私人媒体列表。

> 本项目未经独立安全审计，请保留其他备份，不要把唯一副本只放在本应用里。

## 二、自己构建

### 一键脚本（Windows）

1. 把完整工程压缩包解压到不含中文的短路径，例如 `D:\PrivateVaultPlayer`。
2. 双击 `BUILD-DEBUG-APK.bat`。
3. 首次会自动下载 JDK 21、Android SDK 36 与 Gradle 依赖；完成后 APK 位于：
   `dist\yexia-stage2.3-debug.apk`
4. `scripts\build-debug.ps1` 是脚本本体；第一次运行后已下载内容会被复用。

### Android Studio

打开解压后的 `private-vault-player` 文件夹，等待 Gradle Sync 完成，连接手机或启动模拟器后点 Run。构建产物位于 `app\build\outputs\apk\debug\app-debug.apk`。

### 命令行

```powershell
$env:JAVA_HOME = "C:\path\to\jdk21"
$env:ANDROID_HOME = "C:\path\to\android-sdk"
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest --no-daemon --console=plain
```

## 三、怎么用

### 1. 导入照片 / 视频 / 字幕

解锁后在媒体列表点右上角 **导入**：

| 菜单项 | 行为 |
|---|---|
| 选择图片 / 视频（保留原文件） | 系统文件选择器多选图片、视频或 `.srt`；只复制，原件不动 |
| 选择文件夹（保留原文件） | 递归收集文件夹内受支持的图片、视频与 `.srt`（最多 5000 个文件、8 层目录） |
| 选择图片 / 视频并删除原文件… | 第一次确认后打开选择器；选完再做**第二次确认**才开始导入 |
| 选择文件夹并删除原文件… | 同上，两次确认 |

- **只有“夜匣内部保存成功并核验通过”才会尝试删除原件**；导入取消、失败、空间不足时绝不删除原件。
- Android 11+ 的相册媒体属于“非本应用创建”，系统要求用户在弹窗中确认删除；完成后卡片提示
  “原文件仍在普通相册”，点「删除原文件」走 `MediaStore.createDeleteRequest` 系统授权。
- 全部选中原件删除成功才显示“移动完成”；否则明确显示“已导入，但原文件仍保留在普通相册”。
- 导入在 `dataSync` 前台服务中运行，顶部显示进度卡片；可点卡片或通知栏「取消」。
- 取消后已入库的文件保留，未完成的临时密文删除；取消后不再继续删除任何原件。
- 导入中切到后台：界面锁定但前台服务持有 `TRANSFER` 租约，导入继续；最后一个租约释放且界面锁定时主密钥清零、数据库关闭。

### 2. 字幕

- 支持 `.srt`，按「同文件夹、同主文件名」与图片/视频配对（例如 `movie.mp4` + `movie.srt`）。
- 支持 UTF-8（带/不带 BOM）、UTF-16 LE/BE（带 BOM）；无 BOM 时先按 UTF-8 严格解码，失败则回退 GB18030（覆盖常见 GBK 字幕）。
- 统一换行为 LF 并转为 UTF-8，单条上限 4 MiB 输入；加密保存在 `SUBTITLE` Blob，元数据写入 `subtitles` 表。
- 未配对的 `.srt` 会跳过并计入「字幕未导入」。

### 3. 相册页

- **打开**：点按缩略图直接打开——图片进入全屏查看器，视频进入播放器；普通点击不会进入选择状态。
- **多选**：点顶部「多选」进入，点项目切换选中，底部「删除所选」批量删除（需确认）。
- **分类**：顶部「全部 / 图片 / 视频」；导入时按扩展名优先识别真实类型。
- **排序**：右上角排序按钮 → 按导入时间 / 名称 / 大小 / 时长；再次点击切换升/降序，偏好写入加密设置表。
- **文件操作**：在查看器/播放器顶部「内容」菜单里重命名、删除；顶部「导出」把当前文件导出到用户选择的位置。
- **删除**：真正删除（加密文件、缩略图、字幕与数据库记录一起删除），不可恢复。

### 4. 安全页

底部切到「安全」，保留阶段 1 的全部能力：立即锁定、启用/关闭生物识别解锁、安全状态列表。

## 四、加密存储格式与落盘位置

所有私有数据都放在 `noBackupFilesDir/vault/` 与 SQLCipher 加密的 `databases/vault.db` 中：

```text
noBackupFilesDir/vault/
├─ keyring.bin              # 阶段 1 的 PIN / 生物识别信封（格式未变）
├─ lockout.bin              # 加密的 PIN 失败计数与锁定截止时间
├─ blobs/<uuid>.pvb         # 原始图片 / 视频密文
├─ thumbs/<uuid>.pvb        # 加密缩略图（JPEG）
├─ subs/<uuid>.pvb          # 加密后的 UTF-8 SRT
└─ staging/                 # 导入中的暂存密文，成功/失败/取消都会清理
```

**Blob 容器（版本 1，magic `PVB2`）**

```text
固定 64 字节头：
  magic(4) | version(1)=1 | type(1) | flags(2)=0 | fileId(16) | salt(16) |
  chunkSize(4) | chunkCount(4) | plaintextSize(8) | reserved(8)=0
之后每块：
  nonce(12) | ciphertext(明文块长度) | tag(16)
```

- `type`：1=原媒体、2=缩略图、3=字幕；媒体分块大小固定 1 MiB，缩略图/字幕也复用同一容器。
- 文件密钥：`HKDF-SHA256(masterKey, salt=文件头随机 salt, info="pvault:blob:v2" || fileId)`，每个 Blob 独立。
- 每块使用 `SecureRandom` 生成新的 12 字节 nonce；AAD = 头全文 || 块序号(4B) || 末块标记(1B) || 本块明文长度(4B)。
- 文件偏移可直接计算，支持随机读取；读取时校验文件头、块数、总长度与每个块的 GCM 标签，任何篡改、重排、截断、追加都会失败。
- 磁盘文件名只使用随机 UUID，不出现原始文件名；原始文件名只保存在加密数据库里。
- 导入先写 `staging/<uuid>.part`，`fsync` 后原子改名到目标目录；失败或取消会删除暂存文件。

**数据库**

- SQLCipher for Android 4.16.0 + Room 2.7.2。口令 = `HKDF-SHA256(M, salt=vaultId, info="pvault:db:v2")` 的 64 位十六进制 ASCII 形式，由主密钥在打开数据库时现场派生；SQLCipher 内部仍会执行自身 KDF。
- 表：`media`、`folders`、`tags`、`media_tag`、`subtitles`、`playlists`、`playlist_items`、`playback_progress`、`transfer_tasks`、`settings`。
- 打开数据库包含 SQLCipher 原生库加载与口令校验，统一在 `Dispatchers.IO` 执行；界面锁屏时不会阻塞首屏渲染。
- `VaultDatabaseHolder` 监听 `VaultSessionManager`：界面锁定且活动租约数为 0 时，主密钥被清零后同步关闭数据库并清零派生口令。

**缩略图与内存缓存**

- 视频缩略图通过 `MediaMetadataRetriever` + 自定义 `MediaDataSource` 直接从“边解密边读”的 Blob 取帧，不生成明文临时文件。
- 图片缩略图在内存中解密后缩放压缩，再以缩略图 Blob 加密保存；单张图片超过 96 MiB 时跳过缩略图生成（保留原文件入库）。
- `ThumbnailLoader` 使用内存 `LruCache`（48 项）；主密钥清零时同步 `evictAll()`。磁盘上不存在明文缩略图。

## 五、测试与验证

本机已执行的自动化验证：

- `:app:assembleDebug` 成功
- `:app:assembleDebugAndroidTest` 成功（仪器化测试 APK 编译通过）
- `:app:assembleRelease` 成功（R8/资源压缩；因环境 lint 任务卡住，release 验证时跳过 lintVital 任务）
- `:app:testDebugUnitTest`：**85 / 85 通过**（0 失败、0 错误）

| 测试类 | 用例数 | 覆盖内容 |
|---|---:|---|
| `EncryptedBlobTest` | 13 | 分块往返、跨块随机读、空/单字节/整块倍数、错密钥、错 fileId/类型、密文/nonce/tag/头字段篡改、块重排、截断/追加、新 nonce、写入参数校验 |
| `HkdfTest` | 3 | RFC 5869 向量、数据库口令编码、域分离 |
| `MediaQueryTest` | 9 | 搜索/文件夹/标签/收藏/类型分类参数绑定、LIKE 转义、排序白名单、排序设置解析 |
| `SubtitleCodecTest` | 7 | UTF-8(BOM)、UTF-16 LE/BE、GBK 回退、换行统一、空/超限拒绝 |
| `VaultSessionManagerListenerTest` | 4 | 租约保护密钥、最后一个租约释放触发监听、异常监听不影响其它监听、副本独立性 |
| `SubtitlePairingTest` | 6 | 同目录配对、跨目录同名不串配、歧义跳过、未配对计数 |
| `OriginalDeletionPolicyTest` | 1 | 取消请求永远压过删除来源 |
| `TrustedSystemFlowGuardTest` | 6 | 一次性豁免、第二次 onStop 必锁定、超时拒绝结果、无结果返回锁定 |
| `AlbumErrorTest` | 3 | 数据库/锁定/IO 异常到安全提示映射（不泄露内部细节） |
| `MoveOutcomeTest`（新） | 3 | 移动完成判定（全部原件删除）、取消优先级、MediaStore 原件 URI 识别 |
| 阶段 1 原有测试 | 30 | PBKDF2 已知向量、信封、密钥环编解码、延时策略、会话基础 |

阶段 2.3 的构建与 JVM 单元测试已在本机完成；视频播放链路、ADTS 音频兼容和结尾连播已在 Redmi K70（Android 16 / HyperOS）真机上完成验证。
`VaultDatabaseInstrumentedTest`（`app/src/androidTest`）已添加并可编译，但尚未在设备/模拟器上运行；
SQLCipher 数据库打开、SAF 导入、UI 交互与前台服务仍需按真机实际情况继续确认。

## 六、工程结构（阶段 2.3 重点）

```text
app/src/main/java/com/privatevault/player/
├─ crypto/     Hkdf / VaultKeyDerivation / BlobFormat / EncryptedBlob（加密核心未改）
├─ storage/    BlobStore、VaultDatabaseHolder/Opener、VaultRepository（含重命名与真正删除）、
│              VaultSessionManager（UI 锁定 + 播放/传输租约）、ThumbnailGenerator/Loader、Diag
├─ player/     PlaybackHolder（进程内共享 ExoPlayer）、PlaybackService（MediaSessionService）、
│              VaultDataSource（边解密边读的 Media3 DataSource）、AdtsNormalizingMp4Extractor
├─ transfer/   ImportManager（导入+核验+删除原件）、OriginalDeleter（MediaStore 授权删除）、
│              MoveOutcome（移动完成判定）、ExportManager、TransferService
└─ ui/         AlbumScreen（极简媒体网格）、AlbumViewModel、ImageViewerScreen、
               VideoPlayerScreen、MainActivity（SAF/导出/原件删除授权/自动锁定）、UnlockedHome
```

## 七、常见问题

- **点击视频后应用闪退（阶段 2.2 问题）**：阶段 2.3 已重写播放连接方式并修正加密数据源契约；排查与修复说明见 `docs/视频闪退根因分析.md`，诊断日志用 `adb logcat -s YexiaDiag:V`。
- **部分旧视频从头一直缓冲、拖到末尾才能播放**：属于 ADTS-in-MP4 音频封装兼容问题，阶段 2.3 后续修复已加入 `AdtsNormalizingMp4Extractor`，详见 `docs/视频缓冲根因与修复.md`。
- **导入完成但普通相册里还有原文件**：Android 11+ 对“非本应用创建”的媒体要求用户在系统弹窗中确认删除；完成后卡片提示“原文件仍在普通相册”，点「删除原文件」走系统授权。拒绝时原文件保留，不会误删。
- **一条视频没有缩略图但有文件名 / 时长**：部分编码无法抽帧，导入仍成功，仅显示占位图。
- **图片缩略图为空**：大于 96 MiB 的图片会跳过缩略图生成，原文件仍已加密保存。
- **需要性能数据**：debug 包解锁时输出 `VaultPerf` 分段耗时（keyring/kdf/lockout/total/db_open/首屏），不输出 PIN、密钥或文件名。

## 八、许可证

本项目基于 [MIT License](LICENSE) 开源。
