# Muse Space 1.3.36（466）候选版

从 1.3.35（465）升级。保留应用包名、ARM64 架构、权限、快捷方式和频道偏好。覆盖安装需使用原正式签名，源码包不含密钥。

## Space 恢复与返回

从桌面恢复已存在的 Space 时，窗口回调可能在第一次获得焦点前被替换，服务连接也可能稍后才到。现在在原有 360 毫秒期限内等齐焦点与指定服务连接，按原授权重新核对任务、窗口、分身及目标页。等待不延长原请求期限。超时、退出、失焦、连接身份不符等情况停止本次恢复。

单指拖动在松手时被判为方向改变，会先把事件交回页面，再复用文章点击后的根页面复核。只在仍处于原根页面且键盘未显示时恢复返回处理。拖动本身不会触发退出。

诊断中的 Back checks 最多保留 128 条，和生命周期分开。back_wait_link 表示等待连接。back_link_changed、back_link_lost、back_window_changed、back_guard_rejected 用于定位复核失败。back_attached 表示系统返回回调已注册。back_system_started、back_system_cancelled 和 back_system_invoked 对应系统开始、取消和提交。back_parked 表示移到后台请求成功。一个手势可能触发多个阶段，应用未收到的手势无法计数。

## 聊天和 Space 网页外链

普通 HTTP 和 HTTPS 链接优先交给 Android，保留原始限制和系统已选的应用。Android 11 及以上版本如果因找不到处理应用而返回 -91、-92 或直接抛出 ActivityNotFoundException，且请求带有 REQUIRE_NON_BROWSER 或 REQUIRE_DEFAULT，则复制请求，只移除这两个限制，再由系统选择一次。保留网址、类别、任务标志及返回路径，不指定 Chrome。已有应用能打开的 X 公开帖子不会重复启动。未安装专用应用时允许系统浏览器接手。

仅对通过普通网页检查且已选系统路径的隐式请求启用。明确指定应用、携带授权或额外参数、要求回传结果、内部链接和登录回调等沿用原处理。权限拒绝不重试。

Share 诊断中，web_non_browser、web_default_only、web_both_required 表示首次请求的限制。web_no_match 和 web_browser_retry 表示在同一次尝试内按普通网页重试。system_accepted 或 system_reused 表示系统接受了请求。sender_paused 和 sender_resumed 可用于核对发起页面的暂停与恢复，无法据此确认网页加载成功。未新增网址、页面文字或包名记录。

## 通知与 Google Play 服务

- 按应用和分身隔离通知分组，避免不同分身使用同名分组时互相撤销。group_scoped 表示分组转换已核对，group_scope_failed 表示系统不支持本次转换，继续尝试原通知。
- Google Play 服务进程退出时不再清掉整个包的通知。应用主动取消、按分身清理和卸载仍生效。没有设置强制停留时间，也不重发已撤销通知。
- post_main、post_worker、post_provider 区分提交者。cancel_one_* 与 cancel_all_* 区分单条取消与批量取消，cleanup_row 表示容器执行清理。仅在有对应提交记录时关联本轮的 N 和 P。post_reused_key 表示此前用过该通知标识，post_timeout_short 表示设置了不超过 10 秒的正超时。两者都不能单独证明取消原因。
- 推送投递、通知调用和注册响应保存在 Delivery checks。常规绑定记录在 Push checks。registration_release_fast 表示从框架连接回调进入到解绑不足 100 毫秒。registration_release_later 表示达到或超过 100 毫秒。两者均不能确认令牌注册或网络投递成功。
- 系统精确匹配到 Google Play 服务退出记录时，SIGKILL 附加粗粒度驻留内存分档。无响应按进程建立到退出记录时间区分首分钟和之后。内存分档与进程优先级无法确定发送信号的一方。
- 新增记录不含通知正文、链接、令牌、手势坐标或真实进程号。P 和 N 仅在同一服务运行期内可比。active 只表示取样时 Android 仍有该通知。

## 回归验证

使用 JDK 21 构建 assembleRelease 和 lintVitalRelease。tests/dual_pins.py 使用 SOURCE_ONLY=1 运行。网页跳转使用 tests/web_routing.py 和 tests/share_launch.py。通知及进程测试入口包括 tests/notifications.py、tests/registration_connection.py、tests/push_process.py、tests/service_lifetime.py 和 tests/exit_signals.py。

云端 Android 37 使用独立测试应用和合成数据验证系统行为。仍须用正式签名在目标设备验证真实 Muse 推送注册、用户可见提示及不同 Space 的恢复情况。
