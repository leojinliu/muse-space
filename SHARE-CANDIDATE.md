# Muse Space 1.3.60（490）真机候选版

基于 test-1.3.59 的 cc1c84907d3d31b0b86bd0535d1255243df4e070。沿用原包名、权限和快捷方式绑定。整合 Codex 1.3.60 补丁与注册进程 lease 保活修补。

- GMS 注册 bind 解析出注册进程后，服务端对该进程槽位 bind keep-alive lease（含点号进程 com.google.android.gms.xxx），持有至注册回复/NEW_TOKEN 被观察到、进程死亡或 120 秒超时。原 60 秒 grace 保留作第二层，不延长。
- 新增探针（仅固定类别/计数）：注册进程类别 reg_proc_*、lease 生命周期 reg_lease_*、grace cancel/skip 原因、累计计数（分发/接收/NEW_TOKEN/grace_destroy 不随 128 条 journal 淘汰）、回桌面后 15/90/300 秒服务端采样 GMS 主/persistent/其他进程存活与进程号、GMS connectivity 回调注册成功/失败计数、alarm set 与 wakelock acquire 按调用方类别计数。
- 真机请问分身一个问题后回桌面等普通消息，之后导出诊断日志：看 reg_lease_bound、grace_destroy、bg_*_live 进程号是否连续、Cumulative 计数是否非零、REGISTER 是否还反复重试。未真机确认前不声称通知已修好。

- 从桌面恢复 Space 时，在入场遮罩上按下仍会终止自动选择并拦住整段触摸，防止误点。已验证的返回监听可以继续处理系统返回和符合条件的左边缘右划。
- 如果恢复过程中标签栏暂时消失或回到未选中状态，遮罩被触碰时仅允许对原先已验证的根页复核一次。窗口、任务、选中标签和键盘状态必须通过检查。实际返回时仍会复核，禁止借此切换标签。
- Back checks 增加 back_cover_kept、back_cover_restored、back_cover_unconfirmed 和 back_drop_*。row / idle 表示标签栏消失或取消选中，tap / yield 表示让出手势，focus / key / motion 表示失焦或其他输入，completed 表示返回处理结束，需结合 back_parked、back_changed 或 back_refused 看结果。仅记录固定类别。

真机请保留原图标，先右划回桌面，等待 40 秒后再点机器人 Space，图标打开后立即从左边缘右划。重复快速切换不同 Space。根页应回桌面，键盘、详情页、Main Chat 的返回行为应保持正常。另测轻触加载遮罩不会误点下方内容。

## 历史版本

# Muse Space 1.3.59（489）真机候选版

基于 test-1.3.58。只修诊断记录，不改通知行为、Space 逻辑和 grace 时长。沿用原包名、权限、架构和发布签名，覆盖安装保数据。

- GMS grace 事件（gms_grace_enter/rebind/destroy）现在能进日志，Registration 报告新增 grace enter/rebind/destroy 计数。
- Registration 报告不再写死 token present，改为 token state unknown（仍不记录 token 本身）。
- GMS 发出的 RECEIVE/REGISTRATION 分发，目标不是 Muse、或没有目标时也计数（other target / no target），只记类别不记内容。

真机请装上后触发一条普通消息（不是 approve），收到没收到都导出一份诊断日志，看 grace 计数、GMS→Muse attempts 的 other/no target、app receiver 是否变化。

## 历史版本

# Muse Space 1.3.58（488）真机候选版

基于 test-1.3.57 的 c67c7d9c0727a5f93af83eb26c55d89c4d40b2f6。沿用原包名、权限、架构和发布签名。现有快捷方式无需重建。

从 Space 桌面快捷方式进入后，如果系统返回时标签栏暂时缺失，或原标签仍选中但页面标记暂缺，持有输入监听的窗口会等待 48 毫秒再核对一次。复查超过 120 毫秒不再执行。只有原窗口及同一 Space 的根页核验通过，才将任务移到后台。已明确切页时保留应用内返回。新触摸、失焦、键盘弹出或暂停时避免重放旧手势。

如果管理进程被回收，且服务中也找不到原任务的交接记录，点击原图标会尝试联系原分身。仅在已签名的绑定记录、进程、任务和文档一致，原观察者失效，且原根页面确认已停止时才恢复。若页面明确结束，还要通过独立的结束核验并确认旧任务已移除，才按原绑定重建。进程仍在但凭据不足时保留图标，不自动选择其他会话，不重启分身。

真机请先保留原桌面图标。重启手机后先打开第一个 Space，再依次打开同分身其他 Space，返回桌面后点回第一个。也请测试放置一段时间后再次打开。出现异常时请核对 Shortcuts 中的 root_lookup、root_found、direct_session、relay_recovered 和后续结果。root_found 只表示找到候选任务。root_service_missing、root_no_match、root_lookup_timeout 分别表示没有取得服务响应信息、凭据或页面状态不匹配、原分身未及时回应。无需先重置图标。

在完成 release 构建后运行以下检查。

```sh
python3 tests/check_candidate.py
SOURCE_ONLY=1 ROOT_ONLY=1 python3 tests/dual_pins.py
SOURCE_ONLY=1 BACK_ONLY=1 python3 tests/dual_pins.py
SOURCE_ONLY=1 COVER_ONLY=1 python3 tests/dual_pins.py
```

真机请从桌面连续打开机器人 Space 并从左边缘右滑，再试一次闲置后重进。确认能回桌面，键盘和详情页保留正常返回。若仍退到 Main Chat，请保留当时 Back checks 和 Shortcuts 的时间段。back_retry_loading 表示安排了一次复查，back_retry_cancelled 表示取消。back_parked 表示已移到后台。

## 历史版本

# Muse Space 1.3.57（487）真机候选版

基于 test-1.3.55 的 dc233675455154739357b110c6e66a0afccb2700，整合 Codex 1.3.56 补丁与 1.3.55 的 GMS 注册 grace 修补。沿用 com.local.musespace、arm64-v8a 和原发布签名。无需重建快捷方式。

## Space 打开时的画面

- 从桌面恢复独立 Space，退到后台不足 30 秒且原窗口、标签及上次记录匹配时直接展示。闲置较久或缺少匹配记录时，等待现有的稳定性检查。发现标签行消失或恢复到主聊天时重新遮挡。沿用原来的选页次数、授权及返回判定。
- 切换后等目标选中并提交一帧再移除深色遮罩。帧回调等候上限 100 毫秒，整个启动遮罩共用 3.2 秒预算。触摸、窗口失焦或验证失败时沿用原来的退出保护。超时会显示底层页面。系统在应用窗口绘制前展示的任务快照不在遮罩控制范围内。
- 在配置好 Android SDK 和 JDK 21 的仓库根目录运行以下检查。后两组使用 JVM 上的 Android 模拟对象。

```sh
./gradlew :app:assembleRelease :app:lintVitalRelease
python3 tests/check_candidate.py
SOURCE_ONLY=1 COVER_ONLY=1 python3 tests/dual_pins.py
SOURCE_ONLY=1 BIND_ONLY=1 python3 tests/dual_pins.py
```

真机请先打开第二个 Space，右滑回桌面，分别立即、间隔一分钟和长时间闲置后再次打开。然后切换同一分身的不同 Space，检查主聊天是否闪现、是否只需点一次、手势能否直接返回桌面。最后检查主图标进入主聊天。以下为历史记录。

# Muse Space 1.3.53（483）候选版

基于 test-1.3.52 的 ce5673c0b90b0eb97c062767cb6957f9cdeb1476。沿用原包名和权限。需要原发布签名才能覆盖安装。

## 桌面与返回

- 已经选中目标的独立 Space 暖启动多观察两次。若页面在授权前回到同一排未选中的标签，重新执行完整稳定性核对。发生输入或切到其他 Space 时停止。
- 原窗口恢复时若标签栏仍在绘制，短暂复查，只有完整匹配原页面才恢复返回。被动恢复不发起选页。desktop_entry 表示进入桌面转发流程，resume_without_request 表示观察到恢复时没有待核验请求。
- 真机检查原图标切换、闲置后重进、手势返回和主聊天。不要为了测试删除旧的绑定。

## 日志

在帮助页长按版本号，点「清空日志」并确认。按时间截断预览和后续导出，保留绑定和设置。已启用自动导出时会尝试覆盖已选文件。旧记录仍可在本机有限历史缓冲区中保留至轮换，历史导出副本和云端版本不会被删除。换机或修改系统时间会影响时间过滤。

## Registration

- 只汇总近 24 小时内最近 128 条观测，清空后仅统计新事件。按服务内随机分身标签、P 进程和 R 绑定尝试读时间线。R 仅在进程内有意义，不能跨重启沿用。共享连接的重复调用标记 reused，后续回调归原连接。
- +ms 从发起绑定算起，connected+ 从最近一次有效连接回调入口算起。release_requested 是客户端发起解绑，release_client 是解绑调用返回，release_cleanup 是绑定未提交的清理，binder_death 是连接死亡。回调报错不代表成功交付。
- 回复仅记录 Intent 经过的发送和接收位置。无法关联到具体 R。旧区的 no_reply_before_release 仅指该进程未观察到对应时段的 Intent，Messenger 可能另行返回。
- NEW_TOKEN 仅表示观察到刷新事件，ID 字段出现不能证实 token 有效。无法直接获知当前缓存、过期时间、MCS 实时连接和断开原因。传输广播仅作线索。
- RECEIVE 计数是 GMS 或应用接收回调次数。GMS 向 Muse 发起分发另计。动态接收和服务启动可能重叠。网络入口和内部 IPC 可能不可见，不能相减推算丢包量。日志不含令牌、消息正文、链接或真实账号标识。

## 1.3.47 手动绑定

1. 在目标 Space 中用 Muse 原有的添加快捷方式功能，按 Android 提示确认添加。
2. 第一次点新图标。能验证添加时的目标就直接尝试打开，无需手动绑定。
3. 如果出现「绑定当前 Space」，在这个页面切到想要的 Space，核对按钮下的图标名称后点一次，等待约一秒，看到「已绑定当前 Space」即可。无需回桌面再点一次。点 × 可以暂时跳过。
4. 如果提示无法确认，等目标标签稳定后重试。绑定按钮最多显示两分钟。超时后可从桌面重新打开未绑定的图标。切换账号前，请先清除对应分身的快捷方式记录。

## 真机验证

- 同一分身新增机器人 Space，再试另一个分身的同名图标。分别检查首次打开、切换后返回、重启后的目标。
- 在主聊天、切换标签中、返回桌面时不得误存。关闭绑定条不应影响聊天、输入和返回。已绑定图标不应再次提示。
- 不需要重新添加已绑定图标，不需要悬浮窗或无障碍服务权限。

## 1.3.44 设备链接

Muse 发出的普通隐式网页请求中，地址严格匹配 HTTPS、login.tailscale.com 和设备登录或机器管理路径时，交给 Android 系统处理。匹配 /a/ 下的单个设备标识，以及 /admin/machines 列表和单一设备详情。标识限英文字母、数字、下划线和短横线。拒绝将这条例外扩展到含端口、凭据、查询参数、片段、编码路径、应用指定目标、额外数据或授权标记的请求。其他登录及回调仍走原流程。仅调整打开方式，不执行设备批准。

在云端运行 python3 tests/web_routing.py 即可用虚构地址核对系统与分身分流、回退、权限拒绝、普通网页和 X 链接。无需使用有效登录链接。真机验证应使用自己可控的测试设备，核对跳转和返回原聊天即可，不要批准来源不明的设备。日志中 web_system 代表选中系统处理，launch_returned 仅表示启动调用已返回。

## 1.3.43 拍照回写修复

分身访问内容提供方时，旧代理会把文件打开模式和图片类型误改成包名。通过代理回写相机照片时，文件提供方因此可能拒绝读写请求。现对 openFile、openAssetFile、openTypedAssetFile 保留文件模式、类型过滤和调用标记。旧式接口只调整开头的调用包名，新式接口保留已有来源处理。改动也适用于其他经此代理打开的文件。分身隔离、目标检查、取消规则和原有授权范围保持不变。

云端可运行 python3 tests/camera.py。测试通过实际代理类处理写入请求，并验证读取图片时的类型过滤。Android 框架和文件提供方使用测试替身。尚需真机验证系统相机和 Muse 客户端。

1. 用原签名覆盖安装。分别从主聊天及 Space 拍摄无隐私内容，点击确认后检查是否回到原聊天，出现且只出现一个附件，放大预览应正常。无需发送。
2. 取消、丢弃、旋转后确认，再切换分身，检查不重复附图、不串聊天、进出不闪白。再从相册选择图片核对预览。
3. 如果仍失败，请对照同一时段 Share 中的 camera_result_ok、camera_target_unavailable、camera_target_unsafe、camera_write_failed、camera_copy_failed、camera_saved。只记录阶段和时间，不需要照片或聊天内容。

## 后台提醒

- Android 8 及以上可在设置中切换“保护后台消息”，默认开启。仅处理已观察到页面全部停止后提交、有分组、类别为消息、渠道重要性至少为默认且有声音或振动的 Muse 普通子通知。每条符合条件的通知使用独立分组，减少摘要被移除时连带消失的风险。同一条消息更新时沿用保护，只要仍符合消息、渠道和分组条件。分身查询自己的通知时仍看到原来的分组。
- 低优先级、静音渠道、仅摘要提醒的子通知、摘要本身、前台服务和不可清除的通知保持原策略。将有提醒的子通知单独分组可能改变通知栏的排列和整组清除的范围。关闭开关后，后续提交恢复原分组。不会重发已有通知、延长原始超时、阻止明确的取消，或调整系统免打扰和渠道配置。设置中的“通知渠道”可直接打开 Android 通知设置。
- 修正分组名刚好带有分身后缀时的冲突。group_summary 与 group_child 分别标注摘要和子项。group_alert_suppressed 表示分组策略对本项抑制提醒。message_separated 表示已设置独立分组，message_separation_off 表示开关关闭。仍以 submitted 为系统提交调用返回的依据。
- 后台通知在约 10 秒仍存在时，约 30 秒再次查询。row_present_30s、row_missing_30s 和 row_unknown_30s 分别表示仍在、查不到和查询失败。更新、明确撤销会使旧记录的采样失效。采样可能延迟，任何一次查询均无法证明已弹窗、已读或消失原因。
- 在注册响应 Intent 到达时，只根据字段是否存在分类。registration_reply_id_field、registration_reply_error_field、registration_reply_removed_field 分别表示存在标识、错误、注销字段。多个、缺失或不可读取时单独记录。不读取字段值，不记录令牌或消息正文。此处不覆盖直接通过 Messenger 返回的结果。未观察到回包不能据此认定注册失败，出现标识字段也不能证明服务端已注册或推送可达。

## 真机复核

1. 保留当前静音、免打扰和省电配置。分别从两个分身发送问题，右滑回桌面，记录实际收到回复的时间、横幅、声音以及通知栏在 10 秒和 30 秒时的状态。测试期间尽量不重进。
2. 对照同一轮服务内的分身、进程、请求编号。先确认是否有 notify_called、received、submitted，再查分组、active、后续复查与取消时间。不要跨重启关联编号。
3. 若有同组摘要，验证仅清除摘要后的消息保留情况。单条、全部清除和已读撤销应生效。关闭开关后用新消息对照。复核网页和相机返回原聊天。

## 相机进出时的闪白

相机中转页使用独立透明主题，禁用窗口预览、背景变暗和中转动画。仅中转页入口添加无动画标志，Android 14 及以上为中转页设置打开、关闭过渡，较早版本在中转页结束时关闭过渡。保留系统相机及权限弹窗自己的动画。请在深色聊天界面验证首次授权、已授权拍照确认、取消、旋转后返回，并检查原聊天预览和附件数量。厂商相机或系统自身的启动画面仍可能出现。

## 相机返回与聊天附件

仅中转 Muse 要求返回结果的标准隐式拍照。支持缩略图请求及分身私有且允许临时授权的内容提供方。指定相机、其他提供方和其他请求走原流程。系统相机仅获得当次宿主临时文件的授权。回写前复核分身、文件类型、链接数和空文件条件，原图上限 64 MiB，检查尺寸并完成复制后才返回成功。输出模式返回空的结果 Intent，不转交相机的其他数据、路径或授权。临时文件按次清理，下次拍摄原图时清理异常中断遗留超过 24 小时的文件。

- 正常拍摄并确认后优先使用原图。若确认成功、原图文件为空但返回可用缩略图，就将其转为 JPEG 写入原附件，画质可能较低。不会尝试打开相机返回的其他 URI。
- 相机返回取消但在当次临时文件中留下了数据时，中转页会询问是否添加到聊天。必须明确选择添加才检查照片并尝试回写。丢弃、返回或点弹窗外部都不会附图。取消且没有数据时直接返回，保留取消行为。不自动发送消息。
- 真机请用不含隐私的测试物品拍照。分别验证确认、取消、旋转后确认、不同分身切换，检查原聊天是否只出现一份可预览的附件。若出现二次确认，分别验证添加和丢弃。
- Share 仅记录固定分类。camera_output_request 和 camera_preview_request 区分原图和缩略图。camera_dispatched 仅说明启动调用已返回。camera_result_ok 表示相机报告成功，camera_bitmap_only 表示仅有缩略图可用。camera_cancelled 表示未成功且没有进入二次确认。camera_review_file、camera_review_accept、camera_review_drop 分别表示询问、同意、丢弃。
- camera_empty 或 camera_invalid_image 表示没有可用数据或图像校验失败。camera_target_changed、camera_target_unavailable、camera_target_unsafe、camera_write_failed 区分分身或目标变化、无法访问、文件不符合写入条件、复制失败。camera_saved 仅表示分身回写成功，仍需验证聊天页接收和发送。
