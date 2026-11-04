# MSC — Minecraft Server Client

自研的 Minecraft Java 版**协议客户端**：自己实现握手 / 登录 / 游戏包，不依赖官方客户端，也不是
Fabric / Forge Mod。

特色目标是**第三种游戏模式「服务器运行」**：像原版单人游戏那样一键启动，但背后跑的是
**Paper** 服务端，本机玩家自动加入，用来直接调试 Spigot/Paper 插件。

当前状态：**服务端宿主「服务器运行」尖峰已跑通并量完泄漏账**；LWJGL 主界面按旧 Forge 排布成形
（单人游戏 / 多人客户端 / 焦点服务端 / Plugin·Realms / 设置 + 退出游戏），焦点服务端一面的运行台能在
**服务端控制台**与**焦点视角**之间切，界面明文全在语言文件里；设置分**全局**与**服务端（Paper）**两面；
协议层的编解码与状态机已实测**穿过 play 入口并跑满一轮**：探针玩家靠 MSC 自己写的 VarInt 帧一路走到
`MscProbePlayer joined the game`，之后心跳 13/13、认领传送、`/list`·`/me`·`/say` 和无签名聊天都被服务端
认账（见「协议层实测」）。同一条码现在接进了**生产路径**：条目勾了「自动加入」，起服的最后一步就把
焦点玩家送进世界里站着（`phase=READY` 含这一步），运行台的「焦点视角」那一面摆的是它自己的状态与
原始日志（见「焦点客户端接入实测」）。

## 环境

| 项 | 值 |
| --- | --- |
| JDK | `C:\Users\Keri.KERINIA\.jdks\ms-21.0.10`（Java 21；MC 1.20.5+ / Paper 1.21+ 强制） |
| 构建 | Gradle 8.9 wrapper，项目内自带，无需全局安装 |
| 注意 | 本机 `java` 不在 PATH，命令行跑 Gradle 前先 `export JAVA_HOME="C:/Users/Keri.KERINIA/.jdks/ms-21.0.10"` |
| 服务端候选 | Paper（GPL-3.0，公开构建，`fill.papermc.io/v3` API；1.21.11 最新 build 132） |

## 常用命令

```bash
cd /f/MSC
export JAVA_HOME="C:/Users/Keri.KERINIA/.jdks/ms-21.0.10"

./gradlew.bat build                      # 编译 + 测试
./gradlew.bat run                        # 默认 1.21.11；工作目录是 server/，内嵌起服所需的 JVM 参数已配好
./gradlew.bat run -Dmsc.version=1.20.1   # 切换目标版本
./gradlew.bat test
# 无窗口自检：离屏渲染第 2 帧并导出 PNG，逐像素核对字体与按钮贴图
# run 的工作目录是服务端目录，导出路径一律写绝对路径，否则会落进 server/
./gradlew.bat run -Dmsc.ui.hidden=true -Dmsc.ui.screen=main -Dmsc.ui.dump=F:/MSC/build/ui-main.png
#   screen = main | servers | edit | run | plugins | settings | video | keys | security | paper | confirm | progress
#   -Dmsc.ui.focus.view=true 让运行台直接开在「焦点视角」那一面；-Dmsc.home 指到临时目录就不碰真实 ~/.msc
# 焦点服务端 + 插件模块的端到端探针（不起界面，起服 → 载入 MscProbe → 热载入 MscProbeHot → 启停 → 停服 → 读卸载）
./gradlew.bat runFocusProbe
# 探针插件本身（runFocusProbe 会自动带上；手动打也行）
./gradlew.bat probeMscProbeJar probeMscProbeHotJar
#   MscProbe.jar → server/plugins/（起服时被 Paper 自动扫走）
#   MscProbeHot.jar → build/probe/（plugins/ 里没有，只有界面点「载入并启用」才能让它跑起来）
# 自研协议栈的端到端探针：内嵌起服 → 抄服务端包号表 → status → 用自己的帧把探针玩家送进 play
# → 在 play 里站 14 秒：回心跳、认传送、发 4 条命令和 1 条聊天，最后拿服务端自己的编解码器双向对照
./gradlew.bat runProtocolProbe
#   界面窗口开着时 jar 被 javaagent 钉住，加 -x jar 复用现成的 jar，别去杀用户窗口
#   全量包号表几百行进 build/protocol-ids.txt，原始字节全进 build/protocol-probe.log
#   -Dmsc.probe.port=25577 换端口（默认不碰 25565）
# 焦点客户端端到端探针：走生产路径起服（条目勾了自动加入）→ LocalPlayerGateway 接入 →
# 从「界面那一侧」代玩家发命令与聊天，最后打服务端那边的回话做对照
./gradlew.bat runLocalPlayerProbe  # 日志建议重定向到 build/local-player-probe.log；默认端口 25578
```

直接跑 jar：

```bash
"$JAVA_HOME/bin/java.exe" -Dstdout.encoding=UTF-8 -Dmsc.version=1.21.11 -jar build/libs/MSC-0.1.0.jar
```

IntelliJ IDEA：Open 项目目录即可，Gradle 同步后 toolchain 会从 `gradle.properties` 列出的本机 JDK 里挑 21
（已关闭 Gradle 联网下载 JDK）。

## 目录结构

```
src/main/java/dev/msc/client/     入口与启动参数
    MscClient.java                main，解析 msc.version
    BuildInfo.java                读取构建写入的版本号
src/main/java/dev/msc/protocol/   协议层（版本常量在这里）
    ProtocolVersion.java          版本 id + 线上协议号
    MinecraftVersions.java        版本表 + DEFAULT + byId 查询
    ServerStatus.java             status 回包 JSON 的字段
    ProtocolProbe.java            端到端探针（runProtocolProbe）：抄包号表 → status → 连服进 play → play 心跳/聊天/命令 → 编解码对照
    ProtocolClient.java           handshake → login_start → 压缩 → login_finished → configuration → finish_configuration，
                                  探针与焦点客户端共用这一条码；包号查不到就停在原处并说清原因
    PacketTables.java             包号 ↔ 包名的双向表（按状态 + 方向分栏），MSC 手上唯一的号来源
    PacketIdRegistry.java         从服务端加载器把上表抄下来：枚举 <State>Protocols 的 CLIENTBOUND/SERVERBOUND_TEMPLATE
    nbt/NetworkNbt.java           网络 NBT 读侧（根无名字、条目带 u16 名长）—— 聊天组件在线上是棵 NBT
    chat/ComponentText.java       组件 → 一行纯文本：text/extra/contents/score/selector/keybind/nbt；translate 没语言表就照摆 key
    play/PlayWire.java            play 包的字段摆法，一个包一对读写，顺序全部抄服务端包类的 STREAM_CODEC
    play/PlaySession.java         play 会话：认传送、回心跳、发聊天/命令、收聊天；单线程由调用方驱动，号查不到就拒绝发
    packet/PacketBuffer.java      线上字节缓冲：VarInt/VarLong、string=varint(UTF-8 字节数)+UTF-8、大端整数与 float/double
    packet/PacketChannel.java     帧收发：varint(len) + [varint(uncompressed) + zlib|裸包] + varint(id)，含压缩阈值切换与半帧判定
src/main/resources/
    msc-version.properties        构建时展开真实版本号
src/main/java/dev/msc/server/     「焦点服务端」模块
    ServerRunMain.java            驱动入口尖峰：起服 → 停服 → 收线程 → 测量 → halt
    ServerInstance.java           运行门面：状态机 + 单线程 worker + 日志环 + 焦点客户端接入缝
    ServerModuleProbe.java        端到端探针（runFocusProbe），不带界面复现每一步
    ServerLayout.java             服务端目录与 bundle 的出处记账
    EmbeddedPaperHost.java        直连/paperclip 双模式加载、就绪判据、API 停服、摘 hook
    ThreadCensus.java             线程/hook 按加载器归类 + 定点回收
    LeakProbe.java                metaspace / 类数 / WeakReference 卸载读数
    MscServerConfig.java          EULA 与 online-mode 等参数
    ServerPropertiesTuner.java    写 server.properties、eula.txt 与 ops.json（不静默同意 EULA；ops 只动焦点玩家那一行）
    ServerProfile.java            列表条目与 .properties 落盘（含「焦点玩家 OP 权限」这一项）
    PluginJar.java                读 plugins/*.jar 的 plugin.yml（不依赖服务端在跑）
    PluginControl.java            跨 loader 反射 PluginManager：列表 / 载入 / 启停（经 tick 线程排队）
    FocusTarget.java              交给焦点客户端的连接条件
    FocusGateway.java             焦点客户端的接入缝，未接入时如实报告
src/main/java/dev/msc/bridge/     焦点客户端（「服务器运行」的另一半）
    LocalPlayerGateway.java       实现 FocusGateway：协议登录进 play + 后台线程泵包，命令与聊天走队列只在泵线程发
    LocalPlayerProbe.java         端到端探针（runLocalPlayerProbe）：生产路径起服自动接入，再代玩家发命令与聊天
src/main/java/dev/msc/agent/
    ExitPatch.java                ASM transformer：消掉 DedicatedServer.onServerExit 的 System.exit
src/main/java/dev/msc/config/
    GlobalSettings.java           全局设置（~/.msc/settings.properties）：语言、GUI 缩放、全景、新条目默认安全值
src/main/java/dev/msc/i18n/
    Lang.java                     词条表：global + <locale> 两层，缺词条按 key 显示并记账
src/main/java/dev/msc/util/
    Times.java                    时长进位（ms → s/min/h/d/m/y），界面只用这一个格式化口
src/main/java/dev/msc/ui/         界面层（GLFW 窗口 + 立即模式画布）
    Window.java                   窗口、GUI scale、逻辑尺寸变化时重排、离屏截图自检
    GuiGraphics.java              画布原语：三段拉伸按钮、平铺、老版绿进度条、按纹理分批的字串、fit 截断
    MscFont.java                  拉丁像素字体 + MC 位图汉字 + 系统字体兜底，共用一条基线
    MinecraftAssets.java          素材出处记账：内置 → 本机 .minecraft → 程序化兜底
    Panorama.java                 主界面天空盒：六面缺哪面用镜像补，补不出就退回静态图
    Notices.java                  左下角英文 log 式小提示，5 秒后淡出
    GuiButton.java                按钮面：字比面宽就截断，图标按钮按贴图原尺寸画
    screen/MainMenuScreen.java    旧 Forge 排布的主界面（设置那一行右边是退出游戏）
    screen/ServerListScreen.java  焦点服务端列表（骨架照原版多人游戏服务器列表）
    screen/ServerEditScreen.java  新建 / 编辑服务端（骨架照原版创建 / 编辑世界）
    screen/FocusRunScreen.java    运行台：状态、进度、日志、控制台转发；右上角图标切控制台 / 焦点视角
    screen/PluginScreen.java      插件页：磁盘与运行时两张表并一张，启停经 tick 线程
    screen/SettingsScreen.java    全局设置首页（两列半宽 + 整宽完成，排布照原版设置页）
    screen/VideoSettingsScreen.java  全景开关 + GUI 缩放（改完立刻重算窗口）
    screen/KeysSettingsScreen.java   当前真正生效的按键，改键未接线就照实说
    screen/SecuritySettingsScreen.java 新建条目的默认安全值 + EULA / javaagent 两句事实
    screen/PaperSettingsScreen.java 服务端设置（Paper 项，写这台条目的 server.properties）
    screen/ConfirmScreen.java     退出游戏确认
    screen/PlaceholderScreen.java 进度条样式预览
src/main/resources/msc/           打包的原版素材与字体（见「界面素材与字体」）
src/main/resources/msc/lang/      界面词条：global.properties + zh_CN.properties（见「界面文字与语言」）
src/probe/java/dev/msc/probe/     探针插件（独立 source set，只靠本机 server/libraries 里的 paper-api 编译）
    MscProbePlugin.java           进 plugins/，起服时被 Paper 自动扫走的那个
    MscProbeHotPlugin.java        jar 留在 build/probe/，只有「载入并启用」能让它运行
src/test/java/dev/msc/            LangTest（词条读写与缺词条）、TimesTest（进位）、MinecraftVersionsTest、
                                  server/PluginJarParseTest（plugin.yml 平面解析的条数对照）、
                                  server/ServerPropertiesTunerTest（ops.json 只动自己那一行、在线模式不猜 UUID）、
                                  protocol/packet/PacketBufferTest（VarInt / string / 整数与 float/double 宽度对照表钉死）、
                                  protocol/packet/PacketChannelTest（三种帧布局与压缩阈值切换）、
                                  protocol/nbt/NetworkNbtTest（手写 hex 的 NBT 读侧，含 u16 与 varint 前缀不可混用）、
                                  protocol/chat/ComponentTextTest（组件摊平，翻不出人话的字段照摆）、
                                  protocol/play/PlayWireTest（play 包逐字段宽度与往返）、
                                  bridge/LocalPlayerGatewayTest（连不出去时的那几种拒绝各说什么话）
```

规划中的包：`dev.msc.engine`（渲染与方块/实体状态）。`dev.msc.bridge` 已开工 ——
焦点玩家现在走**协议通道**（`LocalPlayerGateway`），当初设想的 `ServerPlayer` **对象特权通道**仍未接，
那条是「不经 socket 直接在进程里造玩家」，见「焦点客户端接入实测」。
`dev.msc.protocol.packet` 已开工（`PacketBuffer` + `PacketChannel`，见「协议层实测」）；
包号表不硬编码，运行时从服务端 registry 抄。

## 版本常量

`MinecraftVersions.DEFAULT` 现在是**临时默认** `1.21.11`（协议号 774）。目标版本定了之后改这一行即可；
`msc.version` 既决定协议号，也应当决定拉取哪个 Paper 构建，两者要在做服务端宿主时合并成同一个来源。
1.21 线的协议号已按 wiki 核对；Mojang 从 2026 年起改用年份版本号（如 `26.3` = 协议 777），
实现具体版本的包结构前，用官方 registry dump 再校对。

## 已定架构

| 决策 | 结论 |
| --- | --- |
| 服务端基线 | **Paper**（GPL-3.0，非 Spigot：Spigot 服务端 jar 需自建才产得出制品）。Folia 分区多线程会让绝大多数插件不兼容，只作实验分支 |
| 运行方式 | **同进程内嵌 + 直连模式**：MSC 自建 `URLClassLoader` 直接加载已解包的 `paper-1.21.11.jar` + `libraries/`，服务端生命周期 = MSC 进程生命周期。停服后**不追求**类加载器卸载（见下节实测），要重启或换版本走子进程 |
| 主界面 | **LWJGL + OpenGL 自绘**，基本素材直接用原版 PNG（按钮三态、logo、1.12 panorama、泥土底、进度条紫条、MC 自带字体）；程序化绘制只当贴图缺失时的兜底，以及没贴图可抄的调试面板 |
| 可视验证 | 混合：官方客户端先做闭环验证插件行为，自研协议客户端并行开发当「探针玩家」；自研客户端是最终形态 |
| 目标版本 | 不写死。`msc.version` 决定协议号与要拉取的 Paper 构建，两者必须同源 |

## 界面素材与字体

打包在 `src/main/resources/msc/` 下，逻辑路径与原版 assets 一致（`textures/gui/…`、`font/…`）。
装载顺序是 **内置 → 使用者自己的 `.minecraft` → 程序化兜底**，命中出处和读失败的条目都会原样打在
主界面左下角那行调试文字上，不靠猜。

| 内容 | 来源 | 备注 |
| --- | --- | --- |
| 按钮三态 `button_light/hover/dark.png` | 从原版 `gui.png` 切出，200x20 | 半宽按钮走三段拉伸（左右各 4 像素不缩放），整张拉宽会把 1 像素描边挤糊 |
| `title/minecraft.png`、`title/edition.png`、`title/background/panorama_0..5.png` | 1.12.2 版本 jar | panorama 必须成套，缺帧也不混 1.18 的美术；本机 1.12.2 的 `panorama_3/5` 连 zip CRC 都对不上，所以内置一份 |
| 泥土底 `options_background.png` | 1.12 | 子界面背景，16x16 一块平铺 |
| 进度条 `progress_bar.png` | 从给的条图里切出的最上面那条紫色渐变，182x10 | 整条压暗当槽、原色那份按 fraction 铺过去当填充；条高必须留 10，压扁会丢掉渐变那几行 |
| 拉丁字形 `font/minecraft-seven.ttf` | MC 自带像素字体 | 大写是 0.656 em，按 24 烘才凑出 16 像素墨迹；基线固定在图集第 16 行 |
| 汉字字形 `font/unifont/glyph_XX.png` × 221 | MC 自带位图字库 | 256x256 一张对应码点高字节，16x16 格对应低字节，alpha 载墨，格底即基线 |

这些是 **Mojang 版权资产**，随 MSC 分发属于灰色地带——仓库里带着是为了"开箱就是原版样子"，对外发布前要换成
由使用者自己拉取的方案。系统字体（微软雅黑一类）只在位图字库缺字时兜底，不随 MSC 分发。

`glyph_60.png`（U+6000..60FF）和 `glyph_CE.png`（U+CE00..CEFF）在本机磁盘上就读不出来（和坏掉的 panorama
同一类损坏），这两段自动落到系统字体，界面不会出现空字。

## 界面文字与语言

界面里没有硬编码的中文：按钮、标题、状态行、详情行全部走 `Lang.t(key, args)`，词条在
`src/main/resources/msc/lang/` 下，UTF-8 读取。

| 文件 | 装什么 |
| --- | --- |
| `global.properties` | 与语言无关的令牌：品牌字（`brand.*`）、原版版权声明与右侧版本行（`footer.copyright` / `footer.version`）、进度条角标（`progress.*`）、语言自己的名字（`lang.name.*`） |
| `zh_CN.properties` | 所有界面文字（`menu.* / serverlist.* / edit.* / paper.* / run.* / phase.* / plugin.* / settings.* / video.* / keys.* / security.* / confirm.* / common.*`）、左下角小提示 `notice.*`、以及「已更改」那行 `footer.modified` |

查词顺序是 **当前语言 → global → 原样返回 key**。缺词条**不藏**：界面直接把 key 摆出来，同时 stderr 打
`[MSC] 缺词条: ...`，进程退出时汇总成一行 `缺词条 N 条`，所以翻漏了什么一眼可见（`Lang.misses()`）。
加一门语言 = 丢一个 `msc/lang/<locale>.properties`，`Lang.available()` 立刻多一项，设置页的语言按钮
从「只有一种时拒绝切换并说明要做什么」变成能循环。

两条刻意的例外：

- **`notice.*` 的值保持简洁英文**（贴在左下角像 log、要能被 grep 到），不是漏翻。
- **服务端运行日志不本地化**：`ServerInstance` / 宿主写进日志环的行、`ServerProfile.summary()` 这些是
  服务端自己记过的东西，跟着界面语言变会让人看不懂自己的日志。

### 底部那两行

左下角**照抄原版客户端那句版权声明**：`Copyright Mojang AB. Do not distribute!`。这句不翻译也不改写 ——
在本机 1.12.2 / 1.18.2 / 1.20.1 / 1.21 / 1.21.3 / 1.21.4 的客户端 jar 里逐个字串核对过，全都是同一个
硬编码字串（Mojang 没给它语言键，中文客户端也显示这句英文），所以它归 `global.properties`。

它上面一行是 MSC 自己加的 `footer.modified`（要翻，在 `zh_CN.properties`）：说明眼前这个客户端不是
Mojang 官方制品，素材与代码都动过。版权声明管「不许分发」，这一行管「别把改动算到 Mojang 头上」，
两行各说各的事。左下角的 log 式小提示因此整体上移一行（`Notices.BOTTOM_ROW`），不跟这两行叠字。

## 设置的两个面

| 面 | 入口 | 改的是什么 |
| --- | --- | --- |
| **全局设置** | 主界面「设置」 | 整个 MSC 进程：语言、视频（全景 / GUI 缩放）、按键绑定、新建服务端条目时的默认安全值。落盘 `~/.msc/settings.properties` |
| **服务端设置** | 「编辑焦点服务端」→「服务端设置...」 | **这一台**服务端的 Paper 项，目前只有游戏模式，写进该条目的 `server.properties` |

两面互不影响：全局默认值只在**新建**条目时套上去，已有条目保留自己的值。GUI 缩放改完走
`Screen.resize()` 立刻重排（不重启进程），主界面的全景开关在返回主界面时生效。
「退出游戏」在主界面设置右边同一行，点击弹确认页；确认后才结束进程。

## 运行台的两面

「焦点服务端」的运行台右上角那个图标按钮（24x24 那张）在两面之间切：

- **服务端控制台** —— 日志环 + 命令转发 + 读数，就是原来那一面。
- **焦点视角** —— 焦点客户端自己那一面：`LocalPlayerGateway` 的状态行（在不在 play、entityId、本端端口，
  会话结束后那份计数仍挂在它后面）+ 服务端对象上记的位置（不是客户端自己报的那一份）+ 它收到的原始日志行
  （连服过程、服务端回给的聊天）。文本框在这一面是**以焦点玩家的身份**发东西：开头是 `/` 走 `chat_command`
  （线上不带斜杠），其余走无签名 `chat`。日志框下沿里贴着一叠走动/转视角按钮（前进、后退、左移、右移、
  上升、下降 / 左转、右转、抬头、低头、起飞），步距与转角各一枚滑条 —— 参数只在界面上调，代码里不留常数。
  **世界渲染还没开工**，所以这一面不画第一人称画面，只显示协议层确实看得见的东西。

状态头那几行的规矩：**进度条只在有终点的活儿期间存在**（准备 / 起服 / 停服），跑完就撤，
下一次有进度才回来；撤掉之后那一行换成「最近: 最后一次动作」，带着真实耗时。就绪或停了之后挂着
一条 100% 的条子只是装饰。时长走 `Times.human`，超过 1000ms 就往前进位（`ms → s → min → h → d → m → y`），
并且**在停服那一刻冻结**，下次起服从 0 走。

## 已验证事实（2026-11-03 尖峰，Paper 1.21.11 build 132）

- bundle 是 **paperclip**：`Main-Class: io.papermc.paperclip.Main`、`Enable-Native-Access: ALL-UNNAMED`。
  内嵌时 MSC 自己的 JVM 也要带 `--enable-native-access=ALL-UNNAMED`。
- 服务端类是**内存里合成的**：`META-INF/versions/1.21.11/server-1.21.11.jar.patch`(22MB) 打在
  Mojang 原版 `mojang_1.21.11.jar`(56MB) 上，**没有 patched jar 落盘**。所以内嵌只能驱动 paperclip 本身，
  而不是去 classload 某个现成文件。
- 版本元数据应直接读 bundle 内的 `version.json`（`id` / `protocol_version` 774 / `world_version` 4671 /
  `java_version` 21 / `stable`），不要硬编码抄 wiki。
- 冷启动耗时：下载 + 打补丁 + `Done (22.958s)!`，另外 `[ReobfServer] Done remapping server in 24833ms`；
  首次落地约 **250MB**（`libraries/` 114 个 jar + Mojang 服务端）。
- `[PluginInitializerManager] Initialized 0 plugins` + `plugins/` 目录已生成——插件加载模块开箱即得，
  不需要也不可能在 Paper 之外重建它。
- status 握手实测通过（`tools/status-probe.mjs`，协议 774 被原样接受），回包带 `enforcesSecureChat: true`。
  1.21.x 默认强制签名聊天，因此 MSC 生成 `server.properties` 时必须把 `enforce-secure-profile` 暴露成参数，
  自研客户端才连得进来。
- Paper 自身提示：1.21.11 落后最新稳定线 6 个版本，当前最新是 **26.3**（Mojang 2026 起年份版本号）。

## 插件载入实测（2026-11-03，`./gradlew runFocusProbe`，日志 `build/focus-probe2.log`）

- **Paper 起服时就扫了 `plugins/`**，并把运行中的那份重映射进 `plugins/.paper-remapped/MscProbe.jar`。
  对同一个 jar 再调 `PluginManager.loadPlugin(File)` 只会得到
  `InvalidPluginException: Plugin didn't load any plugin providers?`。所以「载入并启用」先按 plugin.yml 的
  `name` 问过 `getPlugin(String)` 再决定做什么，实话是：
  `MscProbe 服务端里已经装着并在运行，不需要「载入」——Paper 起服时就扫过 plugins/`。
- **`plugins/` 之外的 jar 能在运行中载入**：`build/probe/MscProbeHot.jar` → `已载入并启用 MscProbeHot`，
  插件列表从 1 个变 2 个，跑起来的那份落在 `plugins/.paper-remapped/unknown-origin/MscProbeHot-1793720117831.jar`。
  界面显示的 jar 路径因此可能不是用户丢进去的那个文件，列表里原样显示重映射后的路径。
- **没有 reload API**：「停用再启用」只重跑 disable+enable，类还是老的；换了 jar 要生效只能停服再起。
- 探针这一轮的计时：起服 26.5s（`Done (25.842s)!`），停服到 `phase=已停止` 约 40s，
  `等待 Server thread（tick 线程） 结束 = true`、`定点收线程 = 5 条`、log4j 后端关闭成功；
  `仍被钉住的 loader = [server]` 是内嵌的既有代价，见下一节。

## 内嵌生命周期与泄漏实测（2026-11-03，`./gradlew runServer`，日志 `spike_direct7/8.log`）

首次跑通同进程「起服 → 停服 → 进程继续活着 → 测量」闭环。原始读数：

| 阶段 | metaspace | loaded 类数 | 存活线程 |
| --- | --- | --- | --- |
| 启动前 | 1MB | 1259 | 1 |
| 服务端就绪（20.5s） | 124MB | 27721 | 37 |
| API 停服后（1117ms） | 124MB | 27923 | 20 |
| 定点收线程（6 条）后 | 124MB | 27943 | 13 |
| 强制 GC 20s 后 | **124MB** | 27933 | 11 |

**结论：同进程内嵌的服务端加载器解不掉。** `仍被钉住的 loader = [对照-应钉住, server]`，metaspace 一点没回落。

探针本身可信（阳性对照）：同源同尺寸的两个对照加载器，丢引用的那个被回收了、钉在静态字段的那个留住了，
所以 `server` 报"钉住"是真结果，不是仪器坏掉。

钉住它的是 11 条**打断不掉的线程**（`interrupt()` + 3s join 只收掉 6 条），全是有名字的子系统线程池：
`Dimension-Data-IO-Worker-1..4`、`Craft Scheduler Thread - 0/1`、`Craft Async Scheduler Management Thread`、
`Netty NIO IO #0`、`spark-monitoring-thread`、`Yggdrasil Key Fetcher`、`pool-8-thread-1`。
它们把 `contextClassLoader` 钉住 → 类不能卸载 → 一个服务端代次的量（约 124MB metaspace + 2.7 万类）永久留在进程里。

已经拆干净的部分（都不再是钉子）：
- **shutdown hook**：`dropHooksOwnedByServer()` 摘掉 `ServerShutdownThread` 后，残留 hook 全是引导/系统的（`Logging-Cleaner`、MSC 自己的 `msc-exit-witness`），与服务端无关。
- **日志后端**：`LogManager.shutdown()` 调用成功，`Log4j2-AsyncAppenderEventDispatcher` 随之消失。
- **`DedicatedServer.onServerExit()` 里的 `System.exit`**：由 ASM agent `dev.msc.agent.ExitPatch` 定点消掉（`ExitPatch 生效 = 是，已替换 1 处 System.exit`），进程才活到能读数。

### 所以泄漏怎么解

1. **不做同进程重启**（采用）。服务端加载器生命周期 = MSC 进程生命周期，代价一次付清，不随插件调试次数累积。
2. **开发循环靠插件级热重载**，不重启服务端：改插件 → 重载插件，服务端进程不动。这是「服务器运行」模式的日常形态。
3. **真要重启服务端 / 切 MC 版本 → 子进程模式**：新起一个 JVM 跑服务端，MSC 通过协议连它。零泄漏，且天然支持多版本并存，
   代价是拿不到同进程的对象特权（见 `LocalPlayerBridge`，那条路要改成走协议 + 桥接插件）。
4. 同进程重启在理论上还能继续拆（逐个反射 `shutdownNow()` 那些线程池），但每一处都是版本相关的私有字段，
   Paper 一升级就得重验 —— 收益只有"省一次进程启动"，风险是稳定的假卸载。**不划算，不做。**



## 协议层实测（2026-11-04，`./gradlew runProtocolProbe`，原始日志 `build/protocol-probe.log`，包号表 `build/protocol-ids.txt`）

探针玩家靠 MSC 自己写的帧连进内嵌 Paper 1.21.11（协议 774，端口 25577，离线模式），一路走到 play。
下面是这一轮拿到的事实，全部对着原始字节，不是从 wiki 抄的。

### 包号的唯一来源是 registry，不是包类

- **1.21.11（mojang 映射）的包类上没有 `TYPE` 静态字段** —— 按类名反射包号那条路读到 0 个、失败 223 个
  （`NoSuchFieldException: TYPE`）。权威号只活在
  `net.minecraft.network.protocol.<state>.<State>Protocols` 的
  `CLIENTBOUND_TEMPLATE` / `SERVERBOUND_TEMPLATE`（类型 `SimpleUnboundProtocol`，即
  `ProtocolInfo$DetailsProvider`）里。
- 枚举方式：`provider.details()` → `Details.listPackets(PacketVisitor)`，visitor 用动态代理接
  `accept(PacketType, int)`；`PacketType` 是 `record (PacketFlow flow, Identifier id)`，flow 反过来校验方向。
- **MSC 因此不硬编码包号**：探针起服后先从服务端加载器把表抄下来，251 个号落
  `build/protocol-ids.txt`（`state  flow  hex  十进制  名字`）。表里没有的号只打不猜，回包直接不发。
- 分布：handshake 1（`0x0 minecraft:intention`）｜status 2+2｜login 6+5｜configuration 20+10｜game 139+66。
- login CLIENTBOUND `0x0 login_disconnect / 0x1 hello / 0x2 login_finished / 0x3 login_compression /
  0x4 custom_query / 0x5 cookie_request`；SERVERBOUND `0x0 hello / 0x1 key / 0x2 custom_query_answer /
  0x3 login_acknowledged / 0x4 cookie_response`。
- configuration CLIENTBOUND `0x1 custom_payload / 0x3 finish_configuration / 0x4 keep_alive / 0x7 registry_data /
  0xc update_enabled_features / 0xd update_tags / 0xe select_known_packs`；
  SERVERBOUND `0x2 custom_payload / 0x3 finish_configuration / 0x4 keep_alive / 0x5 pong / 0x7 select_known_packs`。
- **`game` 的 `0x30` 两边同名不同义**：CLIENTBOUND `minecraft:login`（进 play 的第一包）而
  SERVERBOUND `minecraft:resource_pack` —— 按号查名字必须带状态+方向，这就是不能硬编码的活例。

### 连服状态机：login → configuration → play

实测顺序（每一步的原始帧 hex 都在日志里）：

1. handshake `0x00` = `varint(774) + string(host) + u16(port) + varint(next=2 进 login)`。
2. login `hello` = `string("MscProbePlayer") + uuid`。
3. `0x3 login_compression` 载荷 `8002` → 阈值 **256**，此后帧布局换成 `len + varint(uncompressed) + 体 + id`。
4. `0x2 login_finished` 载荷 32 字节 `12e0964f…0e4d736350726f6265506c6179657200`（uuid + string 名字 + `00` 属性计数）。
5. 回 `0x3 login_acknowledged`（空体），**连接随之换成 configuration 状态**——这一步之后包号表换一套。
6. `0x1 custom_payload` 查品牌：载荷 `0f 6d696e6563726166743a6272616e64 05 5061706572`（通道 `minecraft:brand`，
   内容 `Paper`）→ 回 configuration `0x2 custom_payload`，载荷 `…brand 03 4d5343`（品牌 `MSC`）。
   **上一轮把这个包误读成「被踢，理由 minecraft:brand」**——有了包号表 + 原始帧才知道它是 `0x1 custom_payload`，
   服务端从没踢过；教训是「号 + 名字 + 原始字节」三样得同时打出来。
7. `0xc update_enabled_features`（`0111 6d696e6563726166743a76616e696c6c61` = 1 个 feature `minecraft:vanilla`）
   与 `0x7 registry_data`×N、`0xd update_tags` 收到即可，本轮不该回的不回。
8. `0xe select_known_packs`（`01096d696e65637261667404636f726507312e32312e3131` = core/1.21.11）原样回清单 `0x7`。
9. `0x4 keep_alive`：载荷是 8 字节 long，**同 id 原样回 `0x4`**（本轮 configuration 状态只见到 1 个，
   日志第 182/184 行；进 play 后变成每秒一个，见下一节）。
10. 收到 configuration `0x3 finish_configuration`（原始帧 `02 + 0003`）→ 回 `0x3` →
    服务端 `MscProbePlayer joined the game`、`logged in with entity id 112 at ([world]46.5, 66.0, -8.5)`。
11. 第一包 play = `0x30 minecraft:login` 载荷 108 字节（维度列表里有 `minecraft:overworld`）。
    从这里开始归 `PlaySession`，见下一节。

### play 状态：心跳、认传送、聊天、命令（2026-11-04，`build/protocol-probe.log` 第 188 行起）

`dev.msc.protocol.play.PlaySession` 单线程、由探针的循环驱动，**包号一律问 `PacketTables`，查不到就拒绝发**。
一轮 14 秒的实测结论，每条都是日志里的原始帧：

- **进服的 `minecraft:login` 解到字段**：`playerId=112 维度=minecraft:overworld 模式=creative 视距=10
  种子=0xf49a4eae3765876c 世界清单=[minecraft:overworld, minecraft:the_nether, minecraft:the_end]`。
  解到 `gameType` 就停，后面 `剩余未解字节=7` 照实报数，不拿半截字节凑字段。
- **认传送**：`0x46 player_position` 载荷 61 字节 → `id=1 位置=(46.500, 66.000, -8.500) 视角=0.0/0.0
  相对位=0x00000000` → 回 `0x0 accept_teleportation` 载荷 `01`。服务端随之把玩家钉在那儿，日志出
  `logged in with entity id 112 at ([world]46.5, 66.0, -8.5)`。
- **心跳**：`0x2b keep_alive` 载荷 8 字节 long → 同 id 原样回 `0x1b`。**服务端每秒发一个**（不是 15 秒一次），
  14 秒窗口里见 13 个、回 13 个，一个没漏 —— 漏了就是 `Timed out`。
- **发命令**：`0x6 chat_command` 载荷只有一个 utf，**线上不带前导斜杠**（`/list` 发出去是 `04 6c697374`）。
  四条各测一条路径，日志里的收包和**服务端控制台**逐条对上：
  `/list` → `0x77 system_chat` = `[translate:commands.list.players|MscProbePlayer]`；
  `/me 探针举了举手` → `0x21 disguised_chat` 260 字节，正文 `探针举了举手`；
  `/say MSC 探针说话` → 也是 `0x21 disguised_chat`（258 字节，正文 `MSC 探针说话`；控制台写的是
  `[Not Secure] [MscProbePlayer] MSC 探针说话`）——**1.21.11 的 `/say` 不走 `system_chat`，这是实测纠正**；
  `/这条命令不存在` → `0x77 system_chat` 311 字节且组件带 `color=red`，
  解出来 `[translate:command.unknown.command]这条命令不存在[translate:command.context.here]`。
- **发聊天**：`0x8 chat`（无签名：正文 utf + 时间戳 long + salt long + 签名 `false` + 已阅清单 offset 0 +
  3 字节位图 + 校验 0）40 字节 → 服务端把它当自己的玩家消息广播回来 = `0x3f player_chat` 75 字节，
  发送者 uuid 正是离线算的那个 `12e0964f-dd2e-3d54-9f28-5300084b183c` → 回 `0x5 chat_ack` 载荷 `00`。
  `player_chat` 只解到正文，**尾巴上 38 字节（时间戳/salt/已阅清单/未签名副本/过滤器/聊天类型）标成
  `unparsedBytes` 报数不猜**：一帧一个包，留着不影响下一包。
- **`chunk_batch_finished` → `chunk_batch_received 1.0F`、`ping` → `pong` 同 id**这两条代码里接了，
  但**本轮 14 秒没收到这两种包**（结束时的计数表里根本没有它们）——写在这儿是记账，不是实测。
- **一轮的两个时间点的计数**（日志原样）：
  站定（发第一条命令前）`收到 1986 个包 · 心跳 见2/回2 · 传送 见1/认1 · 发聊天 0 · 发命令 0 · 收聊天 1 条 · 发出字节 31`；
  结束 `收到 13483 个包 · 心跳 见13/回13 · 传送 见1/认1 · 发聊天 1 · 发命令 4 · 收聊天 6 条 · 发出字节 230`。
  **MSC 一整轮只往 socket 写了 230 字节**，剩下的全是服务端在推区块/实体。
- **组件是网络 NBT**：`0x77 system_chat` 载荷 `0a 0800 05 "color" 06 "yellow" 09 0004 "with" …`，
  所以要 `NetworkNbt` + `ComponentText` 才读得出内容。MSC 手上**没有原版语言表**，
  翻译类组件照摆 key：`[translate:multiplayer.player.joined|MscProbePlayer]`；
  纯文本的直接出人话：`MSC 探针说话`、`探针举了举手`。**丑但真**，接语言表是后面的事。
- **焦点玩家没权限时命令是「查无此令」**：非 OP 时 `/list`、`/say` 一律回
  `[translate:command.unknown.command]…[translate:command.context.here]`（Brigadier 把玩家看不见的命令藏掉），
  只有 `/me` 能跑。MSC 因此起服前写 `ops.json`（`level=4`，只动焦点玩家那一行，别人的条目原样留着；
  在线模式下拿不到真 UUID 就照实说不写）。界面上这条是服务端编辑页的「焦点玩家 OP 权限」开关。
- **一轮的量级**：`收到 13483 个包`，其中区块/实体流式包占绝大多数（`level_chunk_with_light=401`、
  `entity_position_sync=467`、`rotate_head`、`block_update=124`…）。这些包**只计数不处理**，
  同类只在第一次打原始帧，否则一次探针两万行会把关键证据埋掉；计数表在日志结尾整份打出来。

### 编解码的对照

**方法**：MSC 写出字节 → 让服务端包类自己的 `STREAM_CODEC.decode` 解；反过来让服务端
`encode` 出字节 → MSC 读，逐字段比。两边都对上才算验证，解不出来就把异常原样打出来。

- **字符串前缀 = UTF-8 字节数**，由服务端自己的编解码器证实：`FriendlyByteBuf.writeUtf("中文abc😀")` 写出的
  `0d e4b8ad e69687 616263 f09f9880`，前缀 varint = **13** = UTF-8 字节数（UTF-16 码元数只有 7，是陷阱），
  MSC 这边 `PacketBuffer.writeString` 前缀同为 13，服务端读回来等值。
  顺带一个坑：1.21.11 的 buffer **没有 `writeString(String)`**，得按签名找 `writeUtf`；`PacketProbe` 因此
  改成按参数类型搜方法，找不到就列出所有 `string`/`utf` 命名的方法而不是瞎猜名字。
- **离线 UUID 种子 = `"OfflinePlayer:" + 名字` 的 MD5**（`UUID.nameUUIDFromBytes`）：MSC 算的
  `12e0964f-dd2e-3d54-9f28-5300084b183c` 与服务端日志 `UUID of player MscProbePlayer is …` 及
  `login_finished` 里服务端回写的字节**逐字节相同**。
- **压缩帧两种形态都被真实包证实**：过阈值的走
  `8104 + b40c 789c…`（解压后长度 varint + zlib 流，`789c` 是 zlib 头），没过阈值的走
  `e401 + 0007 176d…`（解压后长度 = `00`，后面直接是裸包）。inflate 拿的是服务端自己压的 registry_data，
  不是自制样本。
- **play 的出包挨个让服务端包类自己解**（日志第 422–428 行，每条都打出 MSC 的原始字节和服务端读出的字段）：
  `ServerboundKeepAlivePacket` 解 `0102030405060708` → `getId=72623859790382856`；
  `ServerboundAcceptTeleportationPacket` 解 `ac02` → `getId=300`；
  `ServerboundChatCommandPacket[command=time query day]`；
  `ServerboundChatPacket[message=你好 MSC 探针, timeStamp=2023-11-14T22:13:20Z,
  salt=1234605616436508552, signature=null, lastSeenMessages=Update[offset=0, acknowledged={}, checksum=0]]`
  —— 40 字节无签名聊天，时间戳/salt/签名标志位/已阅清单全读对；
  `ServerboundChatAckPacket[offset=7]`；
  `ServerboundClientInformationPacket[information=ClientInformation[language=zh-cn, viewDistance=8,
  chatVisibility=FULL, chatColors=true, modelCustomisation=255, mainHand=RIGHT, textFilteringEnabled=false,
  allowsListing=false, particleStatus=ALL]]` 解 `05 7a682d636e 08 00 01 ff 01 00 00 00`（14 字节，
  比 MSC 自己读出来的字段少一层，正好证明布局是靠服务端解出来的、不是凑的）；
  `ServerboundChunkBatchReceivedPacket[desiredChunksPerTick=1.0]` 解 `3f800000`（**定长 IEEE-754 float，
  不是 varint**）。
  有些包不是 record，`toString` 只有 `XxxPacket@hash`，所以 `fieldsOf()` 反射调 `getXxx()` 把值捞出来打。
- **反过来服务端 `encode` 的字节 MSC 读**：`ClientboundPlayerPositionPacket[id=42,
  change=PositionMoveRotation[position=(1.5, 66.0, -8.5), deltaMovement=(0.0, 0.0, 0.0), yRot=90.0,
  xRot=180.0], relatives=[]]` → 61 字节 `2a 3ff8000000000000 4050800000000000 c021000000000000 …` →
  MSC 读回 `id=42 位置=(1.500, 66.000, -8.500) 视角=90.0/180.0 相对位=0x00000000`，
  逐个字段比 `id 42/42 = true，x 1.5 = true，yRot 90 = true`。
- **两个反射坑（踩过才写下来的）**：`StreamCodec` 的实现是**包内私有的匿名类**（日志里就叫
  `StreamCodec$9`），拿 `codec.getClass().getMethod("decode")` 必 `IllegalAccessException`，
  方法只能从公开接口 `net.minecraft.network.codec.StreamCodec` 上查；netty 那边只有
  `Unpooled.wrappedBuffer(byte[])`，**没有 `copyBuffer`**。注册表相关的 codec 得用
  `RegistryFriendlyByteBuf(ByteBuf, MinecraftServer.registryAccess())`，构造失败就退回普通
  `FriendlyByteBuf` 并把「退回了」这件事照实打进行日志。

### 探针的边界（别当成客户端已完工）

- **play 里做到的是「读、回、发文本」，不是「玩」**：心跳照回、传送认领、命令和聊天发得出去且服务端认账，
  但**一个移动包都没发过**（表里 `0x1d move_player_pos / 0x1e move_player_pos_rot / 0x1f move_player_rot /
  0x20 move_player_status_only` 都有号，代码没接，玩家永远站在那格），
  **区块收了不解析也不渲染**（只进计数表），`player_chat` 尾巴 38 字节没解，聊天**没有签名链**
  （Chaing/密钥对/已阅清单推进都不存在），组件**没有原版语言表**所以翻译类只摆 key。
  焦点玩家已经拿这条码在生产路径里住下了（见「焦点客户端接入实测」），下一刀是**移动与渲染**，
  或者不经 socket 的 `ServerPlayer` 对象通道 —— 不是「把这套帧再写一遍」。
- **加密没碰**：探针条目 `online-mode=false` + `enforce-secure-profile=false`。一旦服务端要验证，
  login 会发 `0x1 hello`（加密请求）+ `0x1 key`，那是另一条路。
- **OP 是 MSC 替焦点玩家写的**：`ops.json` 里那条 `level=4` 只在离线模式下由 MSC 生成（拿真 UUID 的
  在线模式一律拒绝代写），界面开关关掉就删掉自己那一条、别人的条目不动。
- 表里的 `game` 段只打计数（139+66）不进标准输出，全量在文件里；几百行打进终端只会把关键证据埋掉。

## 焦点客户端接入实测（2026-11-04，`./gradlew runLocalPlayerProbe`，原始日志 `build/local-player-probe.log`）

这一节和上一节的区别是**谁在开车**：协议探针自己 new 协议栈；这里探针只造 `ServerInstance` +
`LocalPlayerGateway`，其余全走生产路径 —— 条目勾了「自动加入」，attach 由起服线程做，命令与聊天从
「界面那一侧」的方法（`sendCommand` / `sendChat`）交进去。服务端是 Paper 1.21.11 build 132，
端口 25578，焦点玩家 `MscFocusPlayer`。

- **进得去**：抄包号表 251 个 → `login_start uuid = 8710a36e-c61c-3efd-9915-7317f584c2a8`（离线种子算的，
  服务端 `login_finished` 回的是同一个）→ 压缩阈值 256 → configuration → play。服务端日志原话
  `MscFocusPlayer joined the game`、
  `MscFocusPlayer[/127.0.0.1:56065] logged in with entity id 114 at ([world]55.5, 72.0, 10.5)`；
  attach 的返回值 `在 play · MscFocusPlayer entityId=114，心跳由 msc-focus-player 线程回（进 play 耗时 3104ms）`，
  整个起服 `服务端就绪，耗时 26s`。
- **READY 现在含这一步**：原先 `phase = READY` 在 attach 之前，探针读到的是
  `attached() = false` / `describe() = 还没接入` —— 那是同一个起服线程随后还要花几秒才填真的位置
  （这一次是 3104ms），状态栏亮一句假话。现在 attach 挪进 READY 之前（进度条那一段真在忙，
  「等服务端把世界加载完」后面接「焦点玩家进服中」），同一行读数是 `attached() = true`、
  `describe() = 在 play · MscFocusPlayer entityId=114`。
- **发出去的东西服务端认账**（左：`sendCommand`/`sendChat` 的返回；右：服务端日志那几行）：
  - `命令已排给焦点玩家：me 焦点客户端举了举手` → `MscFocusPlayer issued server command: /me 焦点客户端举了举手`
    + `[Not Secure] * MscFocusPlayer 焦点客户端举了举手`
  - `命令已排给焦点玩家：list` → `issued server command: /list`
  - `命令已排给焦点玩家：这条命令不存在` → `issued server command: /这条命令不存在`
  - `聊天已排给焦点玩家：焦点客户端说话` → `[Not Secure] <MscFocusPlayer> 焦点客户端说话`
  - `sendChat("   ") -> 聊天是空的，没排队` —— 空的根本不上线，不占服务端一次解析。
- **回来的话**（`recentLog()` 里的原样行，界面「焦点视角」那一面显示同一批）：5 条聊天 ——
  进服提示 `[translate:multiplayer.player.joined|MscFocusPlayer]`、`/me` 的 `disguised_chat` 摊平成
  `焦点客户端举了举手`、`/list` 的 `[translate:commands.list.players|MscFocusPlayer]`、未知命令的
  `[translate:command.unknown.command]这条命令不存在[translate:command.context.here]`（组件里带 `color=red`），
  以及自己那句话被服务端回给自己：`player_chat` → `8710a36e-c61c-3efd-9915-7317f584c2a8 焦点客户端说话`，
  MSC 认了 offset（`chat_ack`）。翻译类组件摆的是 key —— MSC 没有原版语言表。
- **会话账**（泵线程收尾时定格，detach 改写不掉它）：
  `收到 3961 个包 · 心跳 见5/回5 · 传送 见1/认1 · 发聊天 1 · 发命令 3 · 收聊天 5 条 · 发出字节 158`；
  停服之后 `attached() = false · describe() = 已断开 · 收到 3961 个包 …`，再调一次 `detach()` 得到
  `焦点客户端本来就没接`，服务端侧是 `MscFocusPlayer lost connection: Disconnected` + `left the game`。
- **只有一个线程往 socket 写字节**：进 play 之后 `msc-focus-player` 一直泵包（一次最多等 200ms，心跳按
  秒来，界面卡帧不会把玩家踢下线）；`sendCommand` / `sendChat` 只往队列里放活儿，取活儿和发送都在泵线程，
  所以不存在两个线程各写半帧。
- **做不到的四种情况一律不连**，返回值把原因说全，由 `bridge/LocalPlayerGatewayTest` 钉住话术（不需要 Paper）：
  条目开在线验证（MSC 没有 Mojang 会话，要的是加密握手）、跑起来的版本协议号没登记（会把已登记的列出来）、
  拿不到服务端 loader（抄不了包号表）、焦点目标还没算出来。连不上和没进 play 也各有一句实话。
- **仍然没有的**：`ServerPlayer` **对象特权通道**（不经 socket 在进程里造玩家）没接，现在这条是协议通道；
  区块与实体只计数不解析，
  聊天没有签名链（`player_chat` 尾巴 38 字节没解），加密没碰（离线 + 不强制签名）。
  「焦点视角」那一面因此只摆这些真值，不画假的第一人称画面。

### 走动、临时提权与 ops.json（同日 17:38 / 17:51 / 18:25 几趟，原始日志 `build/probe-f.txt`、`build/probe-opoff2.txt`、`build/probe-opsfix.txt`、`build/probe-rival3.txt`）

探针条目现在可调的几项全部走命令行透传（`build.gradle` 里登记，不登记就等于没这个参数）：
`-Dmsc.probe.step`（一次走几格，默认 1.0）、`-Dmsc.probe.turn`（一次转几度，默认 15.0）、
`-Dmsc.probe.op`（要不要勾临时提权，默认 true）、`-Dmsc.probe.rival`（先让第二个网关用同一个焦点玩家名
连进去占位，用来验接管那一条分支，默认 false；开着它时自动加入会被关掉，占位和接入按顺序手动做）。

- **移动包真发出去了，服务端认的是它自己那一份坐标**。17:38 那趟从 `55.5, 72.0, 10.5`、视角 `0/0` 起步：
  - `moveForward(1.0)` → `(55.500, 72.000, 11.500)`：yaw=0 是朝南，Z 加 1 ✓
  - `strafe(1.0)` → `(54.500, 72.000, 11.500)`：面朝南时右手是朝西，X 减 1 ✓（早先按 `(cos, sin)` 算的是**左**手，已改）
  - `rise(1.0)` → `(54.500, 73.000, 11.500)`：Y 加 1，靠的是提权那一步顺手给的 `mayfly`，否则服务端一 tick 就把人拽回地面
  - `turn(15, 0)` → 视角 `15.0/0.0`；`turn(0, -15)` → `15.0/-15.0`（抬头是负 pitch）
  - 会话账跟着涨：`走动 3 · 转头 4`，发出字节从 158 涨到 320。
  - 每一行后面那句 `客户端报到 (…)` 是 MSC 自己报上去的数，前面那串是服务端记的数 —— 两个都摆出来，
    对不上就是服务端把包纠回来了，不替它圆。
  - 18:30 那一趟就是这么摆出来的：连着 5 次读数服务端那一份纹丝不动，而 `客户端报到` 一路在变，直到
    `startFlying()` 之后服务端才把最后那份坐标与视角收下。同一份代码在 18:25 前后两趟里都是逐包就认，
    差的是存档里那个人当时站在哪儿、服务端认为他在不在飞 —— 服务端有权不认移动包，这里只如实摆两个数，
    不解释成「走好了」。
- **临时提权是内存里的一条 —— 但「往内存表里加一条」这件事本身会落盘，这点先前判错了**。
  1.21.11 的 `StoredUserList.add()` 末尾自己调 `save()`（字节码里那句 `Could not save the list after
  adding a user` 是证据），`remove()`、`clear()` 一样。改之前那一趟的原始读数是
  `ops.json 就绪后 = 字节 410 … "uuid": "8710a36e-…", "name": "MscFocusPlayer", "level": 4,
  "bypassesPlayerLimit": true` —— 焦点玩家那条真的上过盘，进程要是崩在收回之前就永久留下了。
  现在的做法是**动手前把文件原样存一份，服务端落完盘立刻写回**（前后都在 tick 线程上，中间不会有
  第二支笔比如 `/op` 落盘，所以写回不吞别人的条目）。日志原话
  `[焦点·提权] …（等级 OWNERS=4、无视人数上限；内存里的表由服务端在 add 时自己落了一次盘，MSC 已按
  改动前那份原样写回 - 已按改动前 271 字节原样写回）`；改之后同一趟 `ops.json 就绪后 = 字节 271`，
  内容里没有焦点玩家那条。`[焦点·收回]` 那句同样带写回。
- **起服时 ops.json 的修改时间本来就会变 —— 不是 MSC 干的**：`-Dmsc.probe.op=false` 那趟 MSC 一次都没碰
  ops 表（日志原话 `条目未勾「焦点玩家临时提权」，服务端内存与 ops.json 都不动`），文件照样从
  `09:47:16Z` 变成 `09:51:18Z`，字节数 271、内容与开服前逐字节相同 —— 写它的是 Paper 自己：
  `DedicatedPlayerList.loadAndSaveFiles()` 起服时把每份表 load 一遍再 save 一遍。
  所以探针的判词改成按**内容**判、不按时间判：`这一趟盘上的内容变了吗 = 没变 - 焦点玩家那条只在服务端
  内存里，服务端 add/remove 时各落一次盘，MSC 都按改动前那份写回`，另起一行
  `修改时间 = 动了（写回的就是同一份字节，见上一行）`。
- **接管这一步现在有真数据了**（`-Dmsc.probe.rival=true`）：先用第二个 MSC 网关以同一个焦点玩家名连进去
  占位 —— `对手 attach() -> 在 play · MscFocusPlayer entityId=131 本端端口=57945`、服务端
  `MscFocusPlayer[/127.0.0.1:57945] logged in with entity id 131`；再让焦点网关 attach：
  `[焦点·接管] 焦点玩家名 MscFocusPlayer 由本程序临时接管：已踢掉占名连接 1 条
  [MscFocusPlayer(/127.0.0.1:57945) 已断开]（存档与头像不动，重连即恢复）`，服务端侧跟着是
  `lost connection: 该名字由 MSC 焦点客户端临时接管 - 存档未改动，可稍后重新连接` → `left the game` →
  焦点玩家自己 `joined the game`（entityId 换了一个、本端端口另是一个），命令、聊天、走动照常。
  占位那条也是 MSC 开的连接（本程序没有第二条造连接的路子），但接管那段只认「同名 + 远端端口不是本端
  端口」，对第三方连接同样成立。
  顺手修掉一处假话：被踢之后那个网关的 `describe()` 原先一直停在「在 play」，现在跟着连接一起改口 ——
  `已断开（该名字由 MSC 焦点客户端临时接管 - 存档未改动，可稍后重新连接） · 收到 2137 个包 …`。

## 里程碑

1. `dev.msc.server`：Paper 构建获取（fill API）→ 内嵌宿主 → 生命周期与日志转发（**已完成**，见上节实测）
2. `dev.msc.protocol`：VarInt / PacketBuffer / handshake+status → 探针玩家进服 → play 心跳/认传送/
   聊天/执行命令（**已完成**，见「play 状态」一节；命令要能用得先把焦点玩家写进 `ops.json`）。
   未做：移动包、区块与实体解析、聊天签名、加密
3. `dev.msc.bridge`：焦点客户端接进生产路径 —— **协议通道已完成**（自动加入 → 进 play → 代玩家发命令与
   聊天，见「焦点客户端接入实测」）。未做：`ServerPlayer` **对象特权通道**（不经 socket 在进程里造玩家）、
   移动包
4. `dev.msc.engine`：LWJGL 窗口与 GL 主界面，接「服务器运行」入口 —— **主界面已完成**（在 `dev.msc.ui`），
   「加入服务端」的实际起服动作接在里程碑 1/2/3 的宿主、协议层与焦点客户端上；方块与实体渲染未开工
5. 官方客户端闭环：自动加入本机 Paper，作为插件行为的可视验证台

`server/` 已被 `.gitignore` 排除（内含 Mojang 版权制品，不要提交）。
