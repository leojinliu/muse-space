# Muse Space 1.3.34（464）候选版

基于 1.3.33（463）。包名、ARM64 架构、权限和快捷方式记录格式保持不变。覆盖安装需要沿用原正式签名。源码包不含签名密钥。

## Space 恢复和返回

- 从桌面唤起旧任务时，如果窗口正在替换回调且还没有首次焦点，暂存一次已核验的请求，最多等待 360 毫秒，且不能超过原授权期限。首次聚焦后重新核对任务、窗口、分身、授权和目标。遇到输入、失焦、停止、超时或授权失效就放弃。通过 resume_focus_wait、resume_focus_ready 和 resume_focus_cancelled 区分这些阶段。
- 先前已核实并通过返回手势放到后台的 Space，在没有新快捷方式请求的情况下恢复，也能单独恢复系统返回处理。要求同一个窗口、任务、页面标记顺序和选中项，执行返回前再次核对。此路径不点击标签，不授予新导航权限。back_resume_check、back_resume_ready、back_resume_mismatch 分别表示开始核验、已挂接和未通过。back_parked 表示移到后台的请求成功。
- 若窗口已经变化或页面无法确认，保留应用原有返回行为。恢复时主线程有响应并不代表已经进入目标 Space。没有逐次手势记录时，不能从停留时间反推手势数量。

## 普通网页链接

通用网页处理程序匹配到携带 CLEAR_TOP、SINGLE_TOP、NEW_DOCUMENT、NO_HISTORY 或 NO_ANIMATION 的普通隐式网页请求时，允许 Android 处理一次原始请求。识别部分公开文章标题中的 code 和 state，保留查询、片段和认证回调的限制。指定目标、权限授予、需要返回结果、站内地址和专用深链继续保留原路径。URL 规则无法覆盖全部自定义认证流程。

对照 Share 中的 web_compat_flags、web_system、system_accepted、sender_paused、sender_resumed。web_result、web_flags、web_auth 等说明保留原路径的原因。launch_returned 仅表示调用返回。诊断不记录网址或聊天内容。

## 通知和 Google Play 服务

在 Push checks 中按同一轮服务和提供方进程追踪 gms_bind_last、gms_bind_unbound、gms_bind_destroying、gms_bind_destroyed、gms_bind_detached。服务仍处于启动状态时可见 gms_bind_retained。失败或耗时达到 5 秒时分别记录 gms_bind_release_failed 和 gms_bind_release_slow。进程突然结束时，异步记录可能不完整。对于系统唯一匹配的 SIGKILL，gms_kill_* 补充退出时的进程重要性分组，不能识别信号来源。没有新增后台唤醒、轮询、保活或自动重发。

registration_connected 表示绑定回调到达。推送注册结果、消息接收、通知调用、宿主提交、系统采样和取消需分开核对。一次 active 只能说明该次采样存在通知条目。

## 复核范围

分别覆盖冷启动、多个 Space 交替打开、停留在 Main Chat 后从桌面启动、从最近任务恢复、键盘和弹窗、右滑返回、打开文章后回到原页面。通知测试需要真实登录环境，分别记录退后台和预期提醒的时间，对照 15、90 和 300 秒的采样。快速重进可能结束上一轮采样。云端测试使用模拟页面和本地接收程序，不能替代真实分身、原始链接及远端推送验证。
