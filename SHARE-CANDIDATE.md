# Muse Space 1.3.32（462）候选版

基于 1.3.31（461），正式编译沿用原包名、正式签名和 ARM64 架构。覆盖升级即可，保留分身、快捷方式和诊断文件授权。

## 后台通知

- 服务管理端从零记录启动编号，只有启动服务才递增。多个代理连接共享同一服务时，最后一个连接解绑后才调用 onUnbind。仅绑定的服务在此时销毁。已启动的服务按 onUnbind 的返回值决定下次是否调用 onRebind。过期解绑不会重建服务。
- Push checks 和 Guest checks 分开存放，每组最多 48 条。旧记录可能仍在 Guest checks 中。服务端最多 160 条，整个导出上限 48 KiB。只记录预定义事件、时间和临时进程编号。记录有采样、去重和写入限制。
- 按服务启动周期核对分身标记及进程。Muse 进程和 Google Play 服务进程编号不同。registration_bind_ok 表示绑定请求被接受。registration_wait_5s 表示延迟检查运行时还未观察到连接回调。registration_released_pending 表示等待期间释放。registration_connected 表示已转发非空回调，还需要注册响应和实际收件证据。
- Google Play 服务侧记录 gms_bind_enter、gms_bind_service 或 gms_bind_cached，随后可能记录 gms_bind_ready、gms_bind_null 或 gms_bind_failed。解绑可见 gms_bind_shared 或 gms_bind_last。进程迅速终止时异步记录可能未落盘。
- 从 provider、token_route、registration 继续对照推送接收、notify_called、received、submitted、active 和取消。未见通知调用时，单凭后台采样无法判定服务器发过推送。active 只能确认采样时系统里存在条目。
- Google Play 服务退出记录只在进程和时间均匹配、系统报告因信号退出时才显示信号编号。gms_container_kill_* 记录容器请求停止的位置，单独一条不能确定实际退出原因。应用无响应与信号退出分开统计。

## 快捷方式

在已核对的同一窗口首次获得焦点时，若应用替换了回调，允许在有效遮罩下重新安装一次输入保护。保留原验证期限，不延长遮罩。用户输入、失焦、窗口或会话变化会使自动选择失效。resume_first_focus 仅代表输入保护已恢复。仍需查看页面核实最终落点。

## 真机复核

1. 同一分身依次打开不同 Space，回桌面后再打开原图标。对照冷启动、快速重进、闲置后重进，确认目标页和一次右滑返回。不要清数据。
2. 对有、无桌面 Space 的分身分别提问，随即回桌面，等 5 分钟再打开。记录退出、看到通知和再次进入的时间，以及是否已经有回复。保持省电和网络条件一致。
3. 通过 Help 中的版本号查看诊断。先核对生成时间，再比对 15、90、300 秒采样。快速重进可能取消上一次采样。本地读回一致不代表云端同步完成。无需分享聊天内容、网址或令牌。

## 工程检查

使用 JDK 21 和 Android SDK 35 运行 Gradle 的 :app:assembleRelease 和 :app:lintVitalRelease。构建后执行 python3 tests/check_candidate.py。可用 Python 3 分别运行 tests/service_records.py、tests/service_lifetime.py、tests/registration_connection.py、tests/notifications.py 和 tests/exit_signals.py。设置 SOURCE_ONLY=1 后执行 python3 tests/dual_pins.py 可检查快捷方式和手势。云端替代服务无法验证真实账号的注册与投递。
