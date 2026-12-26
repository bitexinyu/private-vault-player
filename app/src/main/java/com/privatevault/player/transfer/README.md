# transfer 包

阶段 2 已实现 **SAF 加密导入**，本包当前包含：

- `TransferManager`：导入请求与进度 `StateFlow`，取消标志；不保存密钥与文件内容。
- `SubtitleCodec`：把 SRT 字幕统一转为 UTF-8（支持 UTF-8 BOM、UTF-16 LE/BE、GB18030 回退与换行规范化）。
- `ImportManager`：多选 Uri / 文件夹树扫描、字幕同名配对、流式加密、缩略图生成、Room 入库、可选删除来源（失败计数）。
- `TransferService`：`dataSync` 前台服务，持有 `TRANSFER` 租约，显示通用进度通知与取消动作。

阶段 2 按精简版约定**未实现**导入断点续跑与 `dataSync` 服务 6 小时超时处理。

后续阶段将在本包补充：

- 阶段 5：原文件解密导出、`.vault` 口令派生与流式备份/还原、完整性校验（续跑暂缓）。
- 阶段 6：回收站手动清空与相关设置（自动清理暂缓）。
