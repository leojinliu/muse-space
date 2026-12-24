# Muse Space 1.3.33（463）候选版

基于 1.3.32（462）。沿用原包名、正式签名和 ARM64 架构覆盖升级。保留分身、快捷方式和诊断文件授权。没有新增权限。

## Space 文章链接

1.3.31 的一次链接点击走了 virtual_route，调用返回约 3.7 秒后原页面停止。现有记录无法确认实际处理程序和退出原因。本版处理能复现的一种分流问题。

- 在 Muse 发起普通 HTTP 或 HTTPS 隐式 VIEW 时，通过现有的分身解析查询取得匹配的过滤器。如果只匹配通用网页处理程序，向 Android 提交一次原始请求。系统选择默认浏览器、已验证的应用或选择器。系统没有可用程序或拒绝打开时提示失败，不重发。
- 显式目标、指定类型、附加数据、授权标志、需要返回结果的请求、已知站内域名和常见认证或回调地址保留原处理逻辑。按域名或路径匹配的处理程序和无法核实的过滤器也保留原路径。URL 规则不能识别所有自定义登录流程。
- Share 中 web_request 表示普通网页请求，web_targeted 表示带有额外约束。web_system 表示选择系统处理通用匹配，web_preserved 表示保留已有匹配。没有虚拟匹配时仍可直接出现 system_call。继续按进程及尝试编号对照 system_accepted、sender_paused 和 sender_resumed。launch_returned 只表示调用返回。诊断不记录网址、令牌、网页或聊天内容。

## 后台通知

在 1.3.32 的 Push checks 基础上，Google Play 服务处理注册请求时，如果准备服务或执行 onBind 耗时达到 5 秒，分别记录 gms_bind_setup_slow 和 gms_bind_call_slow。事件依赖该步骤返回或结束，进程提前退出可能来不及记录。计时使用单调时钟，没有额外唤醒、重新绑定或重发。

按服务启动周期、分身及进程核对 registration_wait_5s、registration_released_pending、registration_connected、注册响应、推送入口和通知链。绑定受理、回调成功与注册成功需分别核实。遇到 gms_exit_anr 或信号退出时，区分服务进程与分身主进程。active 只证明系统采样时条目存在。

## 桌面快捷方式

沿用 1.3.32 的首次焦点保护。在有效恢复请求因窗口回调变化而被拒时记录额外状态。resume_swap_pending 表示仍在等待首次焦点，resume_swap_focused 表示窗口已有焦点，resume_swap_unfocused 表示当前无焦点且未监听，resume_swap_again 表示恢复过回调后再次变化。只记录当时状态，不会重新授权自动点击。resume_responsive 不能证明进入了目标 Space。

## 真机复核

1. 在机器人 Space 打开一条普通公开网页，返回后核对原聊天是否仍可操作。遇到退出请保留时间和诊断，无需重复触发或提供网址。
2. 同一分身交替打开不同 Space，回桌面后重进。对照冷启动、快速重进和闲置后首次点击，确认最终落点和一次右滑返回。
3. 记录提问、离开、看到通知及重进时间。尽量留出 5 分钟，再对照 15、90、300 秒采样。快速重进可能取消上轮采样。保留原省电和网络设置。

## 工程检查

用 JDK 21 和 Android SDK 35 运行 Gradle 的 :app:assembleRelease 和 :app:lintVitalRelease。构建后执行 python3 tests/check_candidate.py。网页回归执行 python3 tests/web_routing.py 和 python3 tests/share_launch.py。绑定与通知执行 tests/service_lifetime.py、tests/service_records.py、tests/registration_connection.py、tests/notifications.py 和 tests/push_process.py。快捷方式执行 SOURCE_ONLY=1 python3 tests/dual_pins.py。替代服务无法验证真实账号推送。
