# 第三方声明

[项目首页](README.md) · [贡献指南](CONTRIBUTING.md)

Salt Enhancement 的原创代码和文档采用 [MIT 许可证](LICENSE)。下列组件保留各自的版权和许可声明。

## SPW SMTC Fix

Salt Enhancement 的 [SMTC 应用名称和图标修复](src/main/kotlin/dev/gaboron/enhancement/smtc) 改编自 GaBoron 的 [SPW SMTC Fix v0.1.1](https://github.com/GaBoron/SPW-SMTC-Fix/tree/v0.1.1)。该组件采用 MIT 许可证。

Copyright (c) 2026 GaBoron

[原始版权及许可全文](src/main/resources/META-INF/LICENSE-SPW-SMTC-Fix.txt) 随插件包分发，位于 `classes/META-INF/LICENSE-SPW-SMTC-Fix.txt`。

## 接口与运行时依赖

- [SPW Hook Helper](https://github.com/GaBoron/SPW-Hook-Helper) 用于适配 SPW 宿主内部接口，Copyright © 2026 GaBoron，采用 [GPL-3.0-only](https://github.com/GaBoron/SPW-Hook-Helper/blob/main/LICENSE)。插件内嵌该库，无需单独安装。完整许可与署名见包内 `classes/io/github/gaboron/spwhooks/` 下的 `LICENSE` 和 `NOTICE`。
- [houbb/pinyin](https://github.com/houbb/pinyin)（及其同源依赖 `heaven`、`nlp-common`）用于提供拼音与多音字转换能力，采用 [Apache License 2.0](https://github.com/houbb/pinyin/blob/master/LICENSE.txt)，随插件包分发。

- 插件通过 Moriafly 的 [SPW Workshop API](https://github.com/Moriafly/spw-workshop-api) 接入 Salt Player for Windows，并使用配套的 Gradle 插件生成 `.spmod`。该上游项目采用 [Apache License 2.0](https://github.com/Moriafly/spw-workshop-api/blob/main/LICENSE)。
- [构建配置](build.gradle.kts) 将 Workshop API、Kotlin 标准库、PF4J、Compose Foundation、Salt UI、JNA Platform 和 kotlinx.serialization JSON 声明为 `compileOnly` 依赖。运行时使用 SPW 提供的库。
- [音频解码](src/main/kotlin/dev/gaboron/enhancement/audio/BassDecoder.kt) 使用 SPW 安装目录中的 `bass.dll` 和 `bassalac.dll`。插件包不附带这两个文件。

## Gradle Wrapper

仓库中的 [Gradle Wrapper](gradle/wrapper) 用于启动构建。启动脚本 [gradlew](gradlew) 和 [gradlew.bat](gradlew.bat) 保留原始版权及 Apache License 2.0 声明。`gradle-wrapper.jar` 中的 `META-INF/LICENSE` 包含许可全文。

## 设计与技术参考

| 功能 | 参考资料 |
| --- | --- |
| 收起侧栏时保留图标 | Microsoft Learn 的 [NavigationView 紧凑模式](https://learn.microsoft.com/windows/apps/design/controls/navigationview#leftcompact) |
| 前台播放页保持常亮 | Microsoft Learn 的 [PowerSetRequest](https://learn.microsoft.com/windows/win32/api/winbase/nf-winbase-powersetrequest) |
| 检查插件更新 | GitHub 文档中的[最新 Release 链接](https://docs.github.com/zh/repositories/releasing-projects-on-github/linking-to-releases) |
