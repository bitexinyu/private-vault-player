# player 包

阶段 1 与阶段 2 中，本包保持占位，没有会被编译的占位类；阶段 2 的媒体随机读取能力已在
`com.privatevault.player.crypto.EncryptedBlobReader` 与 `com.privatevault.player.storage.BlobStore`
中实现并通过单元测试，可供后续播放器直接复用。

阶段 3 将在此包内实现：

- `PlaybackService`、ExoPlayer / MediaSession、基于 `EncryptedBlobReader` 的 `VaultDataSource`；
- 分块解密随机读取、字幕注入、倍速与手势控制、播放进度记忆、播放列表/循环/随机。

阶段 4 将实现通知栏与锁屏控制、音频焦点、睡眠定时器、仅音频模式与画质增强接入（PiP 按精简版约定暂缓）。
