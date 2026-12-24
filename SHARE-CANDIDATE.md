# Muse Space 1.3.31（461）候选版

以 1.3.30（460）为基线。正式编译时沿用原包名、正式签名和 ARM64 架构。覆盖升级，保留已有分身、桌面快捷方式和诊断文件授权。无需清数据。

## Space 快捷方式与进程退出

- 再次进入时，若上一次停止通知丢失，向原分身核对任务、进程、页面实例及已保存的会话。短暂等待后最多再核对一次。只有确认已停止才恢复，只有确认已结束且任务确实不存在才走重建流程。不会仅凭超时强行关闭应用。
- 恢复期间若窗口在获得焦点前同步换了回调，同一个窗口可以重新安装一次输入保护。保留原验证期限，遇到用户输入、失焦或身份变化即停止自动选择。resume_before_focus 只代表重新安装保护。确认落点仍需查看实际页面。
- guest_died 与 selection_returned 同时出现时，分别核对 post_waiting、post_query、post_walk、post_sample、post_returned 和 selection_lt100、selection_lt500、selection_lt1800、selection_later。前者记录首次选择后检查走到哪一步，后者记录宿主收到选择结果到观察到退出的时间区间，单位为毫秒。两者都不能说明谁发出了终止信号。
- 遇到上述退出后，同一分身 5 分钟内再次通过快捷方式打开时，会加强选择前的布局检查。短时间内再发生一次同类退出，当前管理进程会暂停该分身的快捷方式 60 秒并提示 selection_paused。期间可直接打开分身，其他分身不受影响。期满后只响应新的点击，不自动重试。
- 系统退出记录必须与进程、用户和时间匹配。SIGKILL 额外记录系统进程重要性和最近一次常驻内存采样区间。kill_rss_small 为低于 256 MiB，kill_rss_medium 为 256 至不足 512 MiB，kill_rss_large 为至少 512 MiB。缺失或零值记为 kill_rss_unknown。单个区间无法证实内存回收。lmk_report_supported、lmk_report_unsupported 和 lmk_report_unknown 仅说明系统是否能单独报告低内存终止。部分设备可能把低内存终止记录为 SIGKILL。

## 后台通知

- 提前核对系统进程号，拒绝已断开或有歧义的调用方。通知提交时单独标记 notify_caller_missing 或 notify_profile_mismatch。Google Play 服务的通知清理单独记为 gms_cleanup，不能当作 Muse 主动撤回提醒。

- 对解析到分身内 Google Play 服务的 Muse 注册绑定，保留原始连接用于容器解绑。系统侧单独使用代理。保留长整型标志位，失败时清理本次新建的映射，避免重复提交。按 Android 版本转发服务连接回调，保留会话参数。
- registration_bind_ok 仅说明系统接受绑定。registration_connected 表示转发了非空连接回调。registration_null、registration_dead、registration_callback_error、registration_unbound、registration_route_missing 分别帮助识别空连接、失效、转发异常、释放和代理路由缺失。
- gms_ended 后尝试按系统进程身份和时间核对退出原因。仅保留分类，无明确匹配记为 gms_exit_unknown。Google Play 服务和分身主进程分别记录。
- 仍需在真机确认注册响应和实际收件情况。结合 registration_response、token_event、push_receiver、notify_called、received、submitted、active 和取消记录判断。active 仅代表采样时系统中存在该条目。不同服务周期的 P 和 N 编号不可互用。

## 从最近任务恢复

- 原分身主进程、用户、令牌、任务和活动栈顶一致时，恢复过程省去一次同步查询系统最近任务。遇到身份不一致、已结束或非栈顶页面时保留原核对流程。
- restart_begin 标记页面重新启动。3 秒后若仍未收到主线程确认，按阶段记录 restart_main_slow、resume_main_slow 或 resume_queue_slow。resume_stack_slow 标记耗时至少 600 毫秒的恢复通知调用。resume_responsive 和 resume_recovered 表示主线程执行了确认任务，尚不能证明界面完成绘制或响应点击。离开页面后旧回调失效。

## 网页跳转

- 在 Share 段中，web_request 表示普通网页请求，web_targeted 表示其他带限制的网页请求。按同一进程和尝试编号查看 virtual_route、system_call、system_accepted、system_threw、launch_returned、sender_paused 和 sender_resumed。应用内网页可能不发起 ACTION_VIEW。
- 普通 HTTP 或 HTTPS 链接在虚拟解析未命中时直接沿用系统分发。无处理程序或被拒绝时提示并返回取消。保留显式目标、带授权和附加参数的请求原有行为。诊断只记录阶段，不保存网址、令牌或聊天内容。

## 真机验证

1. 向一个分身提问后回桌面，先等 5 分钟并查看通知栏。再从最近任务点回同一张卡片，检查可否滚动、输入以及是否已有回复。
2. 按平常顺序从桌面交替打开各 Space，确认目标正确、右滑返回，无反复刷新。若网页跳转再出问题，记录手机时间和看到的最后一个画面即可，无需提供链接。
3. Help 中长按版本号，查看 Shortcuts、Notifications、Guest checks 和 Share。服务事件最多 160 条，分身采样最多 48 条，UTF-8 导出上限 48 KiB。本地读回一致仍需单独核实 Drive 云端同步。

## 工程检查

使用 JDK 21 和 Android SDK 35 执行 Gradle 的 :app:assembleRelease 与 :app:lintVitalRelease。生成 APK 后执行 tests/check_candidate.py。新增的 tests/registration_connection.py、tests/resume_probe.py 和扩展的 tests/shortcut_stack.py、tests/share_launch.py、tests/exit_signals.py、tests/diagnostic_sync.py 可用 Python 3 运行。系统替身和模拟器测试不包含真实账号或厂商推送服务。
