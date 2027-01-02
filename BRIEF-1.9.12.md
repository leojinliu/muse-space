# MuseSpace 1.9.12 简报（Leo 2027-01-02 10:16 CST 批准）

基线：当前 test-1.9.11 工作树（versionCode 591）。新版 versionName 1.9.12、versionCode 592、marker v1912（沿用既有 marker 机制）。不合 main。

## 目标 1：探针
1.9.11 诊断：push_origin found=11，请求 LX/5uf; 真名 LX/5uF;（大小写不敏感解析已生效）。5uF 是 Runnable 单例，run() 只调三处：
- LX/BGH;.(LX/DHP;)V（构造或方法，dump 确认）
- LX/3U8;.A04(LX/4y3;)LX/7Kz;
- LX/3U8;.A06(CancellationException, LX/0Xv;)V
且 scan_complete=0，5uF 调用方清单不完整。

本版探针（只读，沿用既有 dex 扫描框架与大小写不敏感解析）：
- dump BGH、DHP、3U8 三个类：真名解析、字段、方法签名、关键方法 invoke 目标（尤其 BGH 构造/A04/A06 及其调用链一层）。
- 补全 5uF 静态方法 ()V 与 run() 的全部调用方：扫描必须完整；若预算截断，明确报 scan_complete=0 及截断原因/已扫比例，不许静默不完整。
- 新探针优先预算，旧探针挤掉新探针是已知教训（1.9.4）；必要时删/降旧探针。
- 不记消息内容/token 值。

## 目标 2：诊断 log 直写 NAS 工作区
诊断导出直接写 NAS 共享工作区，不再靠 Drive：
- 地址 https://workspace.nobaddays.eu.cc ，双层凭证：Cloudflare Access 头（CF-Access-Client-Id / CF-Access-Client-Secret）+ Authorization: Bearer <工作区钥匙>。
- 上传接口：PUT 到 shared/tasks/ 下（沿用工作区 API 约定，路径如 shared/tasks/diag/diag-<时间>.txt；先看仓库/README 或既有约定，没有就用这个并在代码注释写明）。User-Agent 必须自定义（默认 UA 被 Cloudflare 403，已知坑，如 MuseSpace/1.9.12）。
- 凭证不能硬编码进 APK/仓库。Leo 首次在 app 设置里填三项（Access Client ID、Client Secret、工作区钥匙），存 app 私有本地存储（SharedPreferences 私有或 EncryptedSharedPreferences，用现成依赖，没有就私有 SP+说明）。填一次以后自动用。
- 没填凭证或上传失败：回退原 Drive 导出路径，不丢 log；导出结果在 UI 明示走了 NAS 还是 Drive、成功失败原因类别（不显示凭证值）。
- 诊断内容不变，只换投递通道。

## 边界
- 凭证不进仓库/日志/诊断内容；日志只记成功/失败类别。
- 右划、push_origin、attach 不回归；轮询通知不加回（Leo 已定去掉）。
- 不改通知行为本身，探针只读。
- 签名钥匙不在仓库，你不需要签名，云端编译出 unsigned 即可。
- 失败两次停下报告；设计点先做可用默认并在交付说明写清。

## 完成标准
- versionCode 592 / 1.9.12 / marker v1912。
- 探针三类 dump + 5uF 调用方完整扫描（或明确截断报告）在诊断输出里。
- 设置里可填三项凭证、诊断导出优先 NAS、失败回退 Drive、UI 明示通道。
- 源码级测试/编译检查能跑的跑过；diff 自查无凭证、无无关改动。
- 交付说明：改了哪些文件、Leo 首次怎么填凭证、风险点。
