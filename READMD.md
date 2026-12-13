# TunneLight 构建与发布指南

[返回项目首页](README.md) · [Android 工作流](.github/workflows/android.yml) · [构建记录](https://github.com/wojustme/TunneLight/actions/workflows/android.yml) · [下载发布版](https://github.com/wojustme/TunneLight/releases/latest)

## 本地构建

在 macOS 或 Linux 安装 JDK 17、Go 1.26.0、Android SDK Command-line Tools、Bash、Python 3、curl、tar 和 shasum。确保 `JAVA_HOME` 和 `ANDROID_HOME` 指向对应安装目录，`java`、`javac`、`go` 已加入 PATH。macOS 可以用 `/usr/libexec/java_home -v 17` 查找 JDK。

```sh
git clone https://github.com/wojustme/TunneLight.git
cd TunneLight
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/27.2.12479018"
sdkmanager 'platforms;android-35' 'build-tools;35.0.0' 'platform-tools' 'ndk;27.2.12479018'

scripts/build-libbox.sh
shasum -a 256 -c docs/rules.sha256
./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease
scripts/package-test.sh
```

[内核脚本](scripts/build-libbox.sh) 会校验 sing-box v1.14.9 源码的 SHA-256，用固定版本源码依赖的 gomobile 编译 arm64 AAR，启用 gVisor 与 uTLS，原生库按 16 KiB 页对齐。从 0.1.0 升级源码时请重新运行脚本，旧版 AAR 缺少内存回收接口。之后可复用 `app/libs/libbox.aar`，内核版本、构建脚本或 [Android 内核源码](scripts/libbox) 变更时需要重建。

| 文件 | 用途 |
| --- | --- |
| `app/build/outputs/apk/debug/app-debug.apk` | 本地调试 |
| `app/build/outputs/apk/release/app-release-unsigned.apk` | R8 优化后的未签名文件，交给签名步骤 |
| `dist/TunneLight-<版本>-arm64-test.apk` | 用本机 Android 调试证书签名的精简测试包 |
| `dist/release/TunneLight-<版本>-arm64-v8a.apk` | 通过发布证书核验的安装包 |

## GitHub Actions

| 触发方式 | 产物 |
| --- | --- |
| 向 main 推送、对 main 提交拉取请求、手动运行 Android | 检查规则校验和，构建内核，运行单测、lint 和两种构建，在 Artifacts 中提供 `TunneLight-arm64-test`，保留 14 天。 |
| 推送与应用版本相同的 `vX.Y.Z` 标签 | 通过构建后在独立任务中签名并验证证书、包名、版本号、架构、对齐和大小。自动创建 GitHub Release，上传 APK 和 `SHA256SUMS`。 |

下载测试包时进入 [Actions](https://github.com/wojustme/TunneLight/actions/workflows/android.yml)，打开成功的构建，下载并解压 Artifacts。不同构建的临时调试签名可能不同。日常升级请使用 Release 附件。

## 维护者发布流程

1. 修改 [gradle.properties](gradle.properties) 中的 `androidVersionName` 并递增 `androidVersionCode`。版本名采用三段数字，例如 0.1.3。
2. 在 `docs/releases/vX.Y.Z.md` 编写对应版本的说明，可参考 [v0.1.2](docs/releases/v0.1.2.md)。缺少说明文件时采用 GitHub 自动生成的发布记录。
3. 合入 main 并检查构建结果。在待发布的提交上执行以下命令。请勿重复使用或移动已发布的标签。

```sh
version=$(sed -n 's/^androidVersionName=//p' gradle.properties)
git tag -a "v$version" -m "TunneLight v$version"
git push origin "refs/tags/v$version"
```

4. 从 Release 下载 APK 和校验文件，放在同一目录中核验。

```sh
shasum -a 256 -c SHA256SUMS
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose --print-certs TunneLight-*-arm64-v8a.apk
```

发布证书 SHA-256 为 `7b2d16a5ae450fa8ca4d1493713ca9cd876285536063ef74e3f2679102b90641`。文件 SHA-256 随版本变化，证书指纹用于核对签名身份。

## 签名配置

工作流在推送版本标签时读取两个 GitHub Actions Secrets。普通构建不需要发布密钥。

| 名称 | 内容 |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Base64 编码的 PKCS#12 密钥库，别名为 `tunnelight` |
| `ANDROID_KEYSTORE_PASSWORD` | 密钥库与私钥共用的密码 |

维护者应将签名文件和密码分别保管在仓库之外。若需在本机签署同一应用，设置 `ANDROID_KEYSTORE_PATH` 指向备份，通过密码管理器注入 `ANDROID_KEYSTORE_PASSWORD`，构建后运行 [scripts/package-release.sh](scripts/package-release.sh)。脚本核对固定的公开证书指纹，校验失败会中止。派生项目应使用自己的应用 ID、签名和证书指纹。

## 代码导航

- [MainActivity](app/src/main/java/app/tunnelight/MainActivity.kt) 管理授权、界面状态、导入预览和服务绑定。
- [ui](app/src/main/java/app/tunnelight/ui) 包含连接、规则、诊断和设置四个页面。
- [data](app/src/main/java/app/tunnelight/data) 处理协议解析、订阅、规则、加密存储和内核配置生成。
- [vpn](app/src/main/java/app/tunnelight/vpn) 实现独立 VPN 进程、网络适配、通知、磁贴和连接事件。
- [单元测试](app/src/test/java/app/tunnelight/data) 和[模拟器回环测试](docs/verification.md)覆盖配置处理和转发路径。
