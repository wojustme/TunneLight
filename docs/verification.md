# TunneLight 0.1.0 验证记录

2026-12-12　·　Android 15 AOSP 模拟器　·　API 35　·　arm64-v8a　·　1080 × 2340

[回到工程](../README.md)　·　[研发里程碑](plan.md)　·　[交互图](interactions.html)　·　[浏览器原型](prototype.html)

## 可以复现的结果

| 分组 | 操作与证据 | 结果 |
|---|---|---|
| 构建 | JDK 17、Gradle 8.13、Go 1.26.0、NDK r27c。运行 Debug 和 R8 Release 构建、单测、lint，再离线重跑。 | 两种包均可安装。12 项单测通过，lint 0 错误，8 项警告，集中于依赖更新、清单属性和 ABI。整理后重新离线构建并通过 12 项单测，lint 0 错误、3 项警告。远端结果见 [Actions](https://github.com/wojustme/TunneLight/actions/workflows/android.yml)。 |
| 包体 | 对无签名 release 副本使用本地调试签名，运行 apksigner verify、zipalign 和 SHA-256 校验。原生库 LOAD 段对齐 0x4000。 | 本地测试包 共 21,400,768 字节，低于 22 MB。签名 v3 验证通过。发布版 APK 和对应校验和以 [Release 附件](https://github.com/wojustme/TunneLight/releases/tag/v0.1.0) 为准。 |
| 配置 | 三种模式分别生成 JSON，用相同源码版本的 sing-box check 校验。覆盖规则优先级、失效节点回退、DNS、FakeIP、IPv6、自动选点。 | 三份配置均通过内核检查。此项只验证配置接受度。 |
| 首次连接 | 空白安装导入，取消系统授权，再次授权。覆盖安装后重新读取加密配置。 | 拒绝授权后保留节点，批准后建立系统 TUN。断开后返回未连接，测试进程的系统路由恢复到 eth0。 |
| [无网络重试](screens/offline.png) | 模拟器开启飞行模式后点击连接。退出飞行模式并启用 Wi-Fi，再点圆环。 | 无网络时显示连接失败并保留节点。联网重试后回显 HTTP 200，断开后系统路由恢复到 wlan0。 |
| 协议 | [一次性 Base64 订阅](screens/import.png) 包含 Shadowsocks AES-128-GCM、VLESS、VMess、Trojan TLS 公钥固定、VLESS Reality + Vision。每选一个节点都向同一个测试地址发出 GET 请求。 | 五个入口各自收到请求，均返回 HTTP 200 和指定正文。已核对[诊断中的出口](screens/protocols.png)和服务端入口。 |
| [分流与撤销](screens/diagnostics.png) | 从诊断点选 198.51.100.44，默认采用单地址 /32，设为拦截，重发请求，再撤销。 | 拦截时服务端计数不变，诊断页标识拦截与对应 CIDR，旧记录保持原出口。撤销或删除后再次收到 HTTP 200。 |
| [应用名单](screens/apps.png) | 仅代理模拟器日历，检查 com.android.shell 的路由，再撤销。 | 系统 VPN 仍连接，shell 从 TUN 转回 eth0。撤销后 shell 再次经 TUN 到达本机回显服务。尚未用日历本身验证出站。 |
| 生命周期 | 回到系统桌面再请求、回到诊断、切换[深色](screens/dark.png)、全局代理和规则分流、主动断开。 | 后台仍可转发，回前台能读到记录，切换后有回显，断开时系统路由恢复。 |
| 原型 | 本机 Chrome 跑首次导入、拒绝和同意、连接中取消、切换、快速改规则与撤销、断网重试、深色和 375 px 窄屏。 | 交互脚本通过。演示数据保留在网页中。 |

## 内存还需优化

使用 `adb shell dumpsys meminfo app.tunnelight:vpn`。下表来自 R8 精简版，分别在单次连接和经过规则重载后采样，仅看独立 VPN 进程。

| 条件 | TOTAL PSS | .so mmap 的 PSS |
|---|---:|---:|
| 退到后台，发出一次请求，等待 5 秒 | 67,328 KiB（65.8 MiB） | 45,611 KiB |
| 改规则、撤销，回到桌面空闲 60 秒 | 73,827 KiB（72.1 MiB） | 45,891 KiB |

这两次均超过 45 MB 目标。样本的操作历史不同，不能据此确定内存随时间增长。优先在真实 arm64 设备上分开采集冷启动、稳定空闲、切换和规则重载的内存曲线，区分代码映射、Go 堆与 Java 堆，再评估内核裁剪范围。不要只看 Java Heap。

## 复跑本地链路

需要测试用 Android 模拟器、adb、Python 3、OpenSSL 和带 uTLS 的 sing-box v1.14.9。先按[工程说明](../README.md)构建安装。仅对独立测试模拟器使用下列脚本。若本机有多个设备，请指定对应序列号。

```sh
export ANDROID_SERIAL=emulator-5580
python3 scripts/local-check.py check --box /path/to/sing-box
python3 scripts/local-check.py serve --box /path/to/sing-box
```

[测试脚本](../scripts/local-check.py) 在临时目录生成证书、密钥和节点。五个入口只监听本机 127.0.0.1，用 adb reverse 映射到模拟器 23941 至 23945 端口。仅将 198.51.100.44/32 的请求转到本机 23949 回显服务，其余请求拒绝。使用专用模拟器可避免影响日常流量。

把终端输出的一次性订阅粘贴到“导入节点”，确认并连接。在第二个终端执行以下命令，每换一个节点执行一次。预期返回 HTTP 200 和 TunneLight-local-check。检查首个终端的入口标识是否对应所选节点。

```sh
export ANDROID_SERIAL=emulator-5580
python3 scripts/local-check.py probe
adb shell ip route get 198.51.100.44
adb shell dumpsys meminfo app.tunnelight:vpn
```

添加拦截规则后再次 probe 应得不到回显，撤销后恢复。先断开 VPN，再在第一个终端按 Ctrl+C，脚本会关闭监听、移除本次映射并清理临时目录。新一轮应使用新生成的节点。

## 稳定版待验证项

1. **网络与兼容性**　当前证据限于本机回环与 Android 15 arm64 模拟器。还需真机 Android 10、14、15 和较新版本，覆盖真实订阅服务、扫码、TLS 异常、IPv6、双路 DoH、防泄漏、Wi-Fi 与蜂窝切换、系统撤销授权、通知和快捷磁贴。
2. **稳定性**　完成 48 小时熄屏及前后台测试，30 次切换的 p50/p95、首个成功请求耗时和规则生效时延。未对切换速度和长期运行作达标结论。
3. **数据和发布**　现有内置规则集为本地快照。远程 .srs 原子更新、应用版本检查、更多 ABI 尚未交付。发布签名流程见[维护者指南](../READMD.md)。备份已测加密往返、错误密码、非法配置和重复节点，仍需跨设备文件恢复实测。
