# 依赖与上游声明

TunneLight 采用 [GNU GPL v3](../../LICENSE)。本目录保留内核和内置数据的上游许可声明。

| 组件 | 来源和版本 | 声明 |
| --- | --- | --- |
| sing-box / libbox | [SagerNet/sing-box v1.14.9](https://github.com/SagerNet/sing-box/tree/v1.14.9) | [sing-box.txt](sing-box.txt) |
| geosite-cn、geosite-category-ads-all | [SagerNet/sing-geosite](https://github.com/SagerNet/sing-geosite/tree/rule-set) | [sing-geosite.txt](sing-geosite.txt) |
| geoip-cn | [SagerNet/sing-geoip](https://github.com/SagerNet/sing-geoip/tree/rule-set) | [sing-geoip.txt](sing-geoip.txt) |

[规则校验和](../rules.sha256)固定当前内置数据。[构建脚本](../../scripts/build-libbox.sh)记录内核源码的下载地址、SHA-256、编译选项和 gomobile 命令。[上游 go.mod](https://github.com/SagerNet/sing-box/blob/v1.14.9/go.mod) 与 [go.sum](https://github.com/SagerNet/sing-box/blob/v1.14.9/go.sum) 记录 Go 依赖。TunneLight 与上游项目独立维护。

自 0.1.1 起，构建脚本将原生层的已关闭连接记录上限改为 60 条，并加入 [Android 协议注册表](../../scripts/libbox/include/registry.go)与[空闲内存回收逻辑](../../scripts/libbox/memory_android.go)。这些修改随项目按 GPLv3 发布。

## Android 直接依赖

版本以 [app/build.gradle](../../app/build.gradle) 和 [build.gradle](../../build.gradle) 为准。

- [Kotlin](https://github.com/JetBrains/kotlin)、[AndroidX / Compose](https://github.com/androidx/androidx) 和 [Gradle](https://github.com/gradle/gradle)
- [OkHttp](https://github.com/square/okhttp)、[Gson](https://github.com/google/gson) 和 [SnakeYAML](https://bitbucket.org/snakeyaml/snakeyaml)
- [ZXing](https://github.com/zxing/zxing) 和 [ZXing Android Embedded](https://github.com/journeyapps/zxing-android-embedded)
- 测试使用 [JUnit 4](https://github.com/junit-team/junit4) 和 [JSON-java](https://github.com/stleary/JSON-java)

本地执行 `./gradlew :app:dependencies --configuration releaseRuntimeClasspath` 可查看 Android 发布构建的解析依赖树。
