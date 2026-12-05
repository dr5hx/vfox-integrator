---
template: doc
lang: zh
title: 项目注入候选清单
subtitle: vfox 工具、IDE 插件来源和项目写入入口
file: vfox-project-injection-candidates
---
**B 中的 Deno 和 Terraform 已接入。C、D 只提供手动候选，不切换项目能力。** ZigBrains 尚未接入原生工具链选择。

## A 两层插件必须分开判断

| 层 | 提供什么 | 判断依据 |
|---|---|---|
| vfox 插件，例如 `deno`、`terraform` | 安装工具，提供版本和本机路径 | `vfox available`、`vfox list` 和项目声明 |
| IDE 插件或产品模块，例如 `deno`、`org.intellij.plugins.hcl` | 提供 IDE 的运行时、项目设置和写入接口 | Marketplace 发布方、插件描述符和实际启用状态 |

**JetBrains 官方不等于所有 IDE 都内置，也不等于接口稳定。** vfox 已安装工具，或 IDE 有同名插件，都不能代替对正确插件 ID 的检查。

`src/main/resources/META-INF/plugin.xml` 已为 Maven、Gradle、Go、Node.js、Deno、Terraform 声明可选插件依赖。Java、Python、Kotlin 的项目 SDK 写入还要求 IDE 已注册匹配的 `SdkType`。

## B 优先接入：Deno 和 Terraform 已实现

| vfox 工具 | IDE 提供方与插件 ID | 已核实的项目接口 | 接入边界 |
|---|---|---|---|
| Deno `deno` | **JetBrains 官方，按需安装。** [Deno 插件](https://plugins.jetbrains.com/plugin/14382-deno)，ID `deno`。样本描述符依赖 `JavaScript`、`JavaScriptDebugger` 和 `com.intellij.modules.ultimate`。 | 在 `262.9437.22`、`263.7307.101` 两个包核实 `DenoSettings.setDenoPath`。[WebStorm 文档](https://www.jetbrains.com/help/webstorm/deno.html)确认可配置当前项目。 | 只写 Deno 路径，不切换 Node.js 或 Bun。保留项目禁用 Deno 的选择。不自动重启语言服务；若仍用旧路径，可在 IDE 手动重启。 |
| Terraform `terraform` | **JetBrains 官方，部分产品内置。** [Terraform and HCL](https://plugins.jetbrains.com/plugin/7808-terraform-and-hcl)，ID `org.intellij.plugins.hcl`。本机 GoLand 内置；[IDEA 文档](https://www.jetbrains.com/help/idea/terraform.html)要求安装并启用该插件。 | 在 Marketplace `262.11879.74` 和本机 `GO-263.7307.354` 核实 `TfProjectSettings.setToolPath`，且服务属项目级。 | 只写 Terraform 路径。保留 WSL／远程配置，不改 OpenTofu、Terragrunt 或 `required_version`。不运行 Terraform。 |
| Zig `zig` | **社区插件。** [FalsePattern ZigBrains](https://plugins.jetbrains.com/plugin/22456-zigbrains)，ID `com.falsepattern.zigbrains`。JetBrains 的 [Zig](https://plugins.jetbrains.com/plugin/26070-zig) ID 为 `fleet.zig`，属于 Fleet，不能代替 ZigBrains。 | 在 `32.0.0-262` 和 `32.0.0-263` 核实 [项目工具链接口](https://github.com/FalsePattern/ZigBrains/blob/master/core/src/main/kotlin/com/falsepattern/zigbrains/project/toolchain/ZigToolchainService.kt) `setToolchainUUID`。候选表独立存储在 IDE 级。 | 先登记本地工具链，再选择当前项目使用的版本。不改全局默认，不替换 ZLS。 |

在「设置 → 工具 → vfox SDKs → 高级设置 → 项目集成」找到 Deno 或 Terraform 行，勾选「可执行文件」，再激活项目版本或重扫。缺少 IDE 插件、未启用开关或找不到可执行文件时不写入。ZigBrains 仍需测试候选登记和项目重新加载。

本次全量 249 个测试通过，已打包。262 沙箱加载了对应 IDE 插件，验证了项目设置写入。核对 11 次写入操作的成功、跳过或失败日志。未运行 Deno、Terraform CLI，也未在 263 产品实机复验。

## C 手动候选：运行时与 SDK

在已安装版本的详情或右键菜单点「查看手动候选…」。根据提示复制路径，再到相应 IDE 设置手动选。不会登记到原生 SDK 列表，也不会修改项目或全局配置。表中的写入接口只作为调查依据。

| vfox 工具 | IDE 提供方与插件 ID | 候选和手动选择限制 |
|---|---|---|
| Dart `dart` | **Google** [Dart](https://plugins.jetbrains.com/plugin/6351-dart)，ID `Dart` | 在 `511.0.0` 包核实 `DartSdkLibUtil.ensureDartSdkConfigured(Project, path)`。先支持独立 Dart 项目，并保留模块的启用范围。 |
| Flutter `flutter` | **Google** [Flutter](https://plugins.jetbrains.com/plugin/9212-flutter)，ID `io.flutter`。[描述符](https://github.com/flutter/flutter-intellij/blob/main/resources/META-INF/plugin.xml)依赖 `Dart`。 | [Flutter 写入接口](https://github.com/flutter/flutter-intellij/blob/main/src/io/flutter/sdk/FlutterSdkUtil.java)绑定自带 Dart。直接调用还会更新 Dart 更新偏好和已知 SDK 列表。先验证如何只影响目标项目。Flutter 项目不独立切换 Dart。 |
| PHP `php` | **JetBrains** [PHP](https://plugins.jetbrains.com/plugin/6610-php)，ID `com.jetbrains.php`。PhpStorm 提供；其他产品看兼容性和插件状态。 | [项目默认 CLI 解释器](https://www.jetbrains.com/help/phpstorm/configuring-local-interpreter.html)。候选为本地 CLI 可执行文件，不改变已登记解释器或项目默认值。[vfox-php](https://github.com/version-fox/vfox-php)在 Windows 有预编译包。保留 Docker、SSH 和 WSL 解释器。 |
| Ruby `ruby` | **JetBrains** [Ruby](https://plugins.jetbrains.com/plugin/1293-ruby)，ID `org.jetbrains.plugins.ruby`。RubyMine 提供；其他产品看兼容性和插件状态。 | [项目 Ruby 解释器](https://www.jetbrains.com/help/ruby/configuring-language-interpreter.html)。候选为 [vfox-ruby](https://github.com/yanecc/vfox-ruby)安装中的本地解释器。手动选择时保留 gemset 和远程解释器。 |
| Rust `rust` | **JetBrains** [Rust](https://plugins.jetbrains.com/plugin/22407-rust)，ID `com.jetbrains.rust`，本机 RustRover 内置；不用已弃用的 [`org.rust.lang`](https://plugins.jetbrains.com/plugin/8182--deprecated-rust)。 | [项目工具链和标准库](https://www.jetbrains.com/help/rust/rust-toolchain.html)由 `RustProjectSettingsService` 提供。[vfox-rust](https://github.com/andersou/vfox-rust/blob/main/hooks/env_keys.lua)将 `rustc` 和 `cargo` 放在不同目录。验证能使用同一版本，保留 `rust-toolchain.toml`。 |
| .NET `dotnet` | **JetBrains Rider 产品能力**，不是通用 IDEA 插件 | [`.NET CLI executable path`](https://www.jetbrains.com/help/rider/Settings_Toolset_and_Build.html)属 `Solution personal`。需验证 Rider 写入接口和 [`global.json`](https://learn.microsoft.com/en-us/dotnet/core/tools/global-json)兼容性，不改锁定版本。 |
| Elixir `elixir` | **社区** [Elixir](https://plugins.jetbrains.com/plugin/7522-elixir)，ID `org.elixir_lang` | [项目／模块 SDK](https://github.com/KronicDeth/intellij-elixir#project-settings)需要配套 Erlang/OTP。按 Mix 模块配对，不替换 Java 项目的 SDK。 |
| Erlang `erlang` | **社区** [Erlang](https://plugins.jetbrains.com/plugin/7083-erlang)，ID `org.jetbrains.erlang`，发布方 Sergey Ignatov | `0.11.1316` 包确认 `ErlangSdkType`。提供可复制的 SDK 根目录，不自动注册 SDK，也不把它当作 Elixir 插件的接口。 |

## D 手动候选：工具链与 PATH

有明确用途的工具显示可执行文件或安装目录。没有明确 IDE 入口的工具只显示本地 PATH 目录。复制前会重新验证路径仍在该 vfox 安装内，不运行工具。

本次 255 个测试通过，已完成打包。测试覆盖候选规则、菜单、路径失效和复制操作的四类日志。未逐一在各 IDE 的原生设置中手动粘贴验证。

| 范围 | 建议 |
|---|---|
| Clang、GCC ARM、MinGW-w64、CMake、Make、Ninja | 使用 JetBrains [CLion 工具链](https://www.jetbrains.com/help/clion/toolchains.html)和 [CMake Profile](https://www.jetbrains.com/help/clion/cmake-profile.html)手动选择。保留 preset、交叉编译、远程环境和共享工具链。 |
| Scala、Groovy、Grails | 即使有 [JetBrains Scala 插件](https://plugins.jetbrains.com/plugin/1347-scala)或 IDEA 的 Groovy 支持，也不覆盖 Gradle、Maven、sbt 或模块依赖选定的版本。 |
| TinyGo、Tomcat | TinyGo 不写普通 Go 的 GOROOT。Tomcat 服务器安装与项目部署配置分开处理。 |
| 其余注册表项 | ChaosBlade、Crystal、etcd、JDT LS、Julia、kubectl、Lua、MongoDB、mongod、MoonBit、Nim、Protobuf、socialmediascraper-mcp、Typst、Vagrant、V。仅提供 PATH 目录候选，不声称有项目设置入口。 |

## E 已实施：统一项目接入层

- `VfoxProjectSync` 统一处理项目打开、重新扫描、注册 SDK 和项目激活。现有项目 SDK、Node.js、Go、Maven、Gradle 共用此入口。
- 读取项目声明，核对已安装目录和开关，再调用适配器。IDE 插件通过 [可选依赖](https://plugins.jetbrains.com/docs/intellij/plugin-dependencies.html#optional-plugin-dependencies)提供适配器。缺少适配器时记录插件 ID，不安装插件，也不影响终端环境。
- 写入前再次核对项目状态和开关。各适配器保留自身规则，例如 Maven／Gradle Wrapper 和 Gradle 项目关联。运行时接口不兼容记为失败，不阻断其他适配器。
- 用操作编号关联实际成功、失败、取消或跳过。vfox 选择成功不等于 IDE 写入成功。
- 236 个测试通过，本地打包成功。核对 28 次写入尝试的日志，覆盖四类结果。缺插件、接口不兼容、取消与双项目隔离用测试夹具验证；未在无插件 IDE、远程项目或 263 实机复验。
- 后续接入仍需验证对应 IDE 插件、版本和项目写入规则。262 和 263 样本能读取接口，不代表整段版本已通过运行测试。

## F 注册表与本地安装的差异

- 本机 `vfox 1.1.0` 的 `vfox available` 返回 **45 项**。已有原生接入 9 项。C、D 已提供手动路径候选。ZigBrains 仍只走通用 PATH 候选。
- **Bun 不在这次注册表清单里。** 本机保留 vfox Bun 插件 `0.1.6`，但 `vfox list` 没有 Bun 版本。WebStorm `WS-263.7307.348` 内置 JetBrains Bun 插件 `intellij.javascript.bun`，依赖 `NodeJS`。其 `BunSettingsService` 属项目级，标记为内部接口；补齐 vfox 安装来源后再排期。
- 仓库 `src/main/kotlin/com/dr5hx/vfox/inject/VfoxSdkCatalog.kt` 仍含 Bun，不含 `socialmediascraper-mcp`。注册表范围以 CLI 实际结果为准。手动候选基于已安装版本，不会安装插件。
