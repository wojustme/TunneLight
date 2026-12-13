# TunneLight

[![Android](https://github.com/wojustme/TunneLight/actions/workflows/android.yml/badge.svg)](https://github.com/wojustme/TunneLight/actions/workflows/android.yml)
[![下载 APK](https://img.shields.io/github/v/release/wojustme/TunneLight?label=APK)](https://github.com/wojustme/TunneLight/releases/latest)
[![GPLv3](https://img.shields.io/badge/License-GPLv3-08755F)](LICENSE)

TunneLight 是一款基于 Kotlin、Jetpack Compose 和 sing-box 的 Android VPN 客户端。点开一条连接记录就能查看流量去了哪里、命中了哪条规则，还可以直接修改分流方式。

**[下载最新 APK](https://github.com/wojustme/TunneLight/releases/latest)** · [构建与发布指南](READMD.md) · [验证记录](docs/verification.md) · [研发计划](docs/plan.md)

![TunneLight 的连接、分流规则、诊断和设置四个页面](docs/screens/overview.png)

## 安装与连接

支持 Android 10 及以上的 **arm64-v8a** 设备。应用不提供节点或订阅服务，需要自行准备可信的节点配置。

1. 从 [Releases](https://github.com/wojustme/TunneLight/releases) 下载名称以 `-arm64-v8a.apk` 结尾的安装包。每个版本同时提供 `SHA256SUMS`。
2. 点击“导入节点”，粘贴链接、Base64 列表、Clash YAML、sing-box JSON 或 HTTPS 订阅地址，也可以选择配置文件或扫描二维码。[核对导入预览](docs/screens/import.png)后确认。
3. 点击首页圆环，允许系统 VPN 请求。取消授权会保留节点。页面显示“隧道已建立”后，可以在[节点列表](docs/screens/nodes.png)测速或发送实际请求验证出口。
4. 在“规则分流”模式下打开“诊断”，点一条连接记录并[编辑规则](docs/screens/editor.png)。重新访问目标以验证出口，改错时点击“撤销”。旧记录保留当时的实际出口。

> 首次从调试版迁移到 Release 时，签名不同会导致无法覆盖安装。请先导出加密备份，确认文件和密码已保存，再卸载原应用、安装发布版并恢复。后续请沿用同一发布渠道升级。

## 功能

| 页面 | 可以做什么 |
| --- | --- |
| [连接](docs/screens/home.png) | 切换主节点、自动选点、查看实时速率、使用通知或快捷磁贴断开。支持规则分流、全局代理、全局直连。 |
| [规则](docs/screens/rules.png) | 匹配域名、域名后缀、关键词、IP 段和应用包名，指定代理、直连、拦截或具体节点。支持[分应用名单](docs/screens/apps.png)。 |
| [诊断](docs/screens/diagnostics.png) | 核对目标、应用、实际出口和匹配条件。筛选或清空记录，从请求创建规则并撤销。 |
| [设置](docs/screens/settings.png) | 管理订阅、手动刷新、查看用量和到期日，设置 IPv6、FakeIP，导出和恢复加密备份。 |

支持 Shadowsocks、Trojan、VMess、VLESS（含 Reality / Vision），以及部分 WebSocket、HTTPUpgrade 和 gRPC 参数。Clash YAML 只读取 `proxies`，保留自己的规则。预览会显示跳过的条目数。界面跟随系统切换[深色模式](docs/screens/dark.png)。

## 订阅分组与 sing-box 导入

从 [v0.1.2](https://github.com/wojustme/TunneLight/releases/tag/v0.1.2) 起，在“设置”里[展开订阅](docs/screens/subscription-nodes.png)，可以直接查看和选择节点。同一域名下的多个订阅用序号区分。点击“搜索与测速”可按名称或协议搜索，断开 VPN 后还能对该组节点做 TCP 测速。

- **订阅地址**　粘贴 HTTPS 链接。若服务商按客户端返回不同格式，打开“请求 sing-box 格式”。刷新订阅会沿用这个选择。通过 `sing-box://import-remote-profile` 链接打开时，先核对目标地址，再点击“校验并预览”。
- **本地配置**　点击“选择文件”打开 JSON，也可粘贴配置文本。支持含顶层 `outbounds` 的配置、节点数组、单个节点和 Base64 包装的 JSON。文件导入的节点归入“本地导入”。
- **确认导入**　在[预览页](docs/screens/sing-box-import.png)核对节点名称、协议与跳过的条目数。确认后，从首页点击“查看节点”即可切换主节点。

导入器只提取上述四类代理节点。节点的 `tag` 用作显示名。原配置的 DNS、路由、入站和选择策略不会替换应用设置。选择器、直连出口、其他协议、依赖外部证书路径或要求关闭证书校验的节点会被跳过。若没有可用节点，原订阅保持不变。

刷新时优先保留当前节点。若服务商更换密码等参数导致节点标识变化，应用会在原订阅中查找同名同协议节点。找不到时会选择该订阅返回的第一个可用节点。

## 数据与网络行为

- 只在用户主动操作时读取剪贴板或开启相机。HTTPS 订阅不跟随重定向，单次响应限制为 6 MiB，超时 22 秒，合计最多 1,500 个节点。
- 节点与订阅凭据保存在应用私有空间，使用 Android Keystore 和 AES-GCM。**导出的加密备份包含凭据**，请保管好文件和独立密码。
- 诊断页只在内存中保留最近 60 条内核上报的连接。未形成连接的 DNS 拒绝可能不会出现在列表中。
- 本地 DoH 使用阿里 DNS，远端 DoH 经代理访问 Cloudflare。自动选点每 10 分钟请求一次 `www.gstatic.com/generate_204`。断开时的 TCP 测速只检查当前分组的端口连通性，最多同时测试 8 个节点。结果分批显示，关闭列表或退到后台会取消测速。

## 开发与验证

克隆项目后准备 JDK 17、Go 1.26.0、Python 3、Android SDK 35、Build Tools 35.0.0 和 NDK 27.2.12479018。设置 `ANDROID_HOME` 后运行以下命令。

```sh
scripts/build-libbox.sh
./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease
scripts/package-test.sh
```

[构建与发布指南](READMD.md) 包括工具链安装、签名校验、GitHub Actions 和发版步骤。[交互图](docs/interactions.html)与[可点击原型](docs/prototype.html)下载后可在浏览器离线打开，原型使用演示数据。

**0.1.1 实测**　在同一台 Android 15 arm64 模拟器上切换 5 个本地节点、添加并撤销规则，回到桌面空闲 60 秒。独立 VPN 进程的 PSS 从 0.1.0 的 67.1 MiB 降至 36.4 MiB，主要减少的是原生库映射。再次请求成功后为 46.6 MiB。真机切网、长期稳定性与耗电仍需验证。详见[测试条件与结果](docs/verification.md)。

## 许可与致谢

项目采用 [GPLv3](LICENSE)。内核来自 [SagerNet/sing-box](https://github.com/SagerNet/sing-box/tree/v1.14.9)，内置规则来自 [sing-geosite](https://github.com/SagerNet/sing-geosite/tree/rule-set) 和 [sing-geoip](https://github.com/SagerNet/sing-geoip/tree/rule-set)。参见[上游声明及依赖](docs/licenses/README.md)和[规则文件校验和](docs/rules.sha256)。
