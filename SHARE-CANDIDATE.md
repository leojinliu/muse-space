# Muse Space 1.3.30（460）候选版

从 1.3.29（459）覆盖升级，沿用原包名和正式签名。保留已有分身和桌面图标，无须清数据。源码包不含密钥、设备日志或账号资料。

## 后台通知

- 在 Android 9 及以上使用当前 APK 签名者核对 Play 服务。兼容分身保存完整证书轮换历史的情况，要求完整历史按顺序匹配，且最后一项是当前签名。只持有旧证书、多个同时签名者或缺少验证依据时拒绝。系统安装的分身还要核对 APK 来源路径，复制安装的分身另查归档当前证书。
- provider_current 和 provider_rotated 表示校验通过。provider_signer_mismatch、provider_signer_unknown、provider_source_changed 分别表示签名不符、签名信息不足或不支持、来源无法确认。provider_host_missing 和 provider_absent 区分宿主及分身中缺少服务。provider_caller_unknown、provider_caller_changed 和 provider_query_error 表示调用者无法确认、进程状态发生变化或查询异常。
- 这些标记只描述本次检查。服务启动时观察到匹配不能证明已经注册成功。不会把系统拒绝的权限改成允许。

- 检查 Play 服务的推送发送权限时，先核对分身、主进程和已安装服务的签名。仅对这项查询保留原服务包名及设备参数，采用 Android 的权限结果。
- 在 Android 13 及以上解析令牌接收器时，使用查询参数中的标志位。仅当已绑定的 Muse 主进程主动向本分身的 Google Play 服务发送 TOKEN_REQUEST，且签名匹配、接收器唯一、公开、启用且没有权限要求时，才为它准备缺失的接收进程。沿用原广播分发，不代发、不重放。
- 注册广播和响应按分身、目标包和组件过滤，避免重复转发。保留原通知渠道、后台采样、守护服务和会话生命周期。不记录令牌、消息、邀请链接或账号内容。

在 Notifications 中先按服务启动时间分段，再按分身和进程查看。不同服务周期中的 P 和 N 编号不能直接对应。

- token_route_ready 表示清单存在符合条件的接收器。token_route_none、token_route_other、token_route_unknown 分别表示未找到、不满足准备条件、无法核对。token_route_multiple、token_route_restricted、token_route_invalid 进一步区分多个候选、接收权限或可见性受限、目标进程不符合要求。静态检查本身不会唤醒服务。
- registration_permission_ok、registration_permission_denied 和 registration_provider_unverified 区分权限查询结果和服务身份核验失败。registration_lookup 与 registration_no_receiver 标记接收器查询结果。
- token_prepared、token_running 与 token_queued 分别表示接收进程就绪、原已运行与接收任务入队。token_missing、token_ineligible、token_unavailable 表示不同阶段未能准备或分发。registration_profile_blocked 表示目标与分身检查未通过。
- 需要结合 registration_response、token_event、push_receiver 或 push_dynamic、notify_called、received、submitted、active 和取消记录解读。注册响应可能包含错误，active 仅说明采样时系统有这条通知。应用也可能复用已有注册或采用其他推送方式。

## Space 返回

从桌面快捷方式恢复时，若窗口回调已变化，继续拒绝自动切换页面。仅在上一次确实通过返回将该任务移到后台，且原任务、分身、窗口、恢复请求及选中页面均能核实时，通过系统返回接口恢复处理。保留 Muse 当前的窗口回调。失焦、暂停或令牌变化时停止使用旧凭据，真正返回时再次核对页面。callback_changed 仍表示停止自动导航，配合 back_rearmed、back_unconfirmed、back_parked、back_changed 和 back_yielded 区分处理结果。

系统接管的右滑继续使用 Android 返回回调。若应用收到了完整的单指快速右滑，起点在当前窗口的系统左侧手势区、键盘隐藏，且位移和方向符合条件，会重新核验原分身、任务、窗口、焦点和选中的 Space 根页面。只有成功退到后台才取消本次触摸的收尾。核验失败或系统拒绝时继续原生处理。保留点击、长按、普通横向操作和多指手势。不会记录触摸位置。

back_edge_unclaimed 表示收到符合条件的手势抬起事件，结合 back_parked、back_changed 和 back_refused 判断结果。back_edge_kept 表示仅保留返回回调。back_yield_tap、back_yield_direction、back_yield_pointer、back_yield_error 用于区分未识别出移动、方向不符、指针序列中断和输入处理异常。

## 验证

JDK 21，执行 :app:assembleRelease 与 :app:lintVitalRelease。再运行 SOURCE_ONLY=1 python3 tests/dual_pins.py 和 tests 下的 check_candidate、push_process、background_probe、notifications 等脚本。

真机优先用有三个 Space 的分身发一个需稍等的问题，按 Home 后五分钟内不重新打开，先导出诊断再确认回复。桌面第一个图标和机器人图标分别冷启动、右滑、重新打开、再次右滑，检查落点及是否一次返回桌面。保留键盘或弹层存在时的原生返回行为。云端模拟测试不能确认真实推送注册、服务端投递和 One UI 手势表现。
