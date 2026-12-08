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
认账（见「协议层实测」）。同一条码现在接进了**生产路径**：条目勾了「自动加入」，开服的最后一步就把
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
./gradlew.bat run                        # 默认 1.21.11；工作目录是 server/，内嵌开服所需的 JVM 参数已配好
./gradlew.bat run -Dmsc.version=1.20.1   # 切换目标版本
./gradlew.bat test
# 无窗口自检：离屏渲染第 2 帧并导出 PNG，逐像素核对字体与按钮贴图
# run 的工作目录是服务端目录，导出路径一律写绝对路径，否则会落进 server/
./gradlew.bat run -Dmsc.ui.hidden=true -Dmsc.ui.screen=main -Dmsc.ui.dump=F:/MSC/build/ui-main.png
#   screen = main | servers | edit | run | plugins | settings | language | video | access | keys | security | sound | client | music | skin | chat | paper | confirm | progress
#   -Dmsc.ui.focus.view=true 让运行台直接开在「焦点视角」那一面；-Dmsc.home 指到临时目录就不碰真实 ~/.msc
# 焦点服务端 + 插件模块的端到端探针（不起界面，开服 → 载入 MscProbe → 热载入 MscProbeHot → 启停 → 停服 → 读卸载）
./gradlew.bat runFocusProbe
# 探针插件本身（runFocusProbe 会自动带上；手动打也行）
./gradlew.bat probeMscProbeJar probeMscProbeHotJar
#   MscProbe.jar → server/plugins/（开服时被 Paper 自动扫走）
#   MscProbeHot.jar → build/probe/（plugins/ 里没有，只有界面点「载入并启用」才能让它跑起来）
# 自研协议栈的端到端探针：内嵌开服 → 抄服务端包号表 → status → 用自己的帧把探针玩家送进 play
# → 在 play 里站 14 秒：回心跳、认传送、发 4 条命令和 1 条聊天，最后拿服务端自己的编解码器双向对照
./gradlew.bat runProtocolProbe
#   界面窗口开着时 jar 被 javaagent 钉住，加 -x jar 复用现成的 jar，别去杀用户窗口
#   全量包号表几百行进 build/protocol-ids.txt，原始字节全进 build/protocol-probe.log
#   -Dmsc.probe.port=25577 换端口（默认不碰 25565）
# 焦点客户端端到端探针：走生产路径开服（条目勾了自动加入）→ LocalPlayerGateway 接入 →
# 从「界面那一侧」代玩家发命令与聊天，最后打服务端那边的回话做对照
./gradlew.bat runLocalPlayerProbe  # 日志建议重定向到 build/local-player-probe.log；默认端口 25578
# 从原版服务端 jar 导注册表（物品 / 方块 / 实体类型）。JDK 要 ≥ 21（服务端 class 是 21），
# 且**不能**用 Gradle 的 JDK 17；这条跑的是 tools 下的单文件源码，不进构建
/d/jdk-24.0.2/bin/java -Xmx1g -Dstdout.encoding=UTF-8 tools/RegistryDump.java \
  server/versions/1.21.11/paper-1.21.11.jar server/libraries build-out/registry item block entity_type
#   产物 build-out/registry/<表名>.json；只 item 那张打进了 src/main/resources/msc/registry/
#   最后一串是白名单（省略就导所有已初始化的 Registry 字段）；见「原版注册表导表实测」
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
    ServerRunMain.java            驱动入口尖峰：开服 → 停服 → 收线程 → 测量 → halt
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
    LocalPlayerProbe.java         端到端探针（runLocalPlayerProbe）：生产路径开服自动接入，再代玩家发命令与聊天
src/main/java/dev/msc/agent/
    ExitPatch.java                ASM transformer：消掉 DedicatedServer.onServerExit 的 System.exit
src/main/java/dev/msc/config/
    GlobalSettings.java           全局设置（~/.msc/settings.properties）：语言、GUI 缩放、全景、新条目默认安全值
src/main/java/dev/msc/i18n/
    Lang.java                     词条表：global + <locale> 两层，缺词条按 key 显示并记账
src/main/java/dev/msc/item/       物品与背包（物品总表来自原版 jar，见「原版注册表导表实测」）
    ItemTable.java                读 classpath 的 `/msc/registry/item.json`：网络序号 / 名字 / 堆叠上限 / 实现类，读不成留成状态
    ItemRegistry.java             表之上的显示名与贴图缝
    ItemStack.java                **只有 (id, count)** —— 线上 item_stack 的组件补丁还没解，见「大类缺口盘点」
    PlayerInventory.java          41 格（0-8 快捷栏 / 9-35 主背包 / 36-39 护甲 / 40 副手）+ `addFirstFree`：按 id 添的物品只落 0..35 的第一个空槽
    ClientInventory.java          界面与协议共用的那一份共享背包
src/main/java/dev/msc/util/
    Times.java                    时长进位（ms → s/min/h/d/m/y），界面只用这一个格式化口
src/main/java/dev/msc/ui/         界面层（GLFW 窗口 + 立即模式画布）
    Window.java                   窗口、GUI scale、逻辑尺寸变化时重排、离屏截图自检
    GuiGraphics.java              画布原语：三段拉伸按钮、平铺、老版绿进度条、按纹理分批的字串、fit 截断
    MscFont.java                  拉丁像素字体 + MC 位图汉字 + 系统字体兜底，共用一条基线
    MinecraftAssets.java          素材出处记账：内置 → 本机 .minecraft → 程序化兜底
    ProcessPanel.java             主界面右上角进程面板：服务端/焦点客户端、状态、进度、警告与变化轮播
    Panorama.java                 主界面天空盒：六面缺哪面用镜像补，补不出就退回静态图
    Notices.java                  左下角英文 log 式小提示，5 秒后淡出
    GuiButton.java                按钮面：字比面宽就截断，图标按钮按贴图原尺寸画
    screen/MainMenuScreen.java    旧 Forge 排布的主界面（设置那一行右边是退出游戏）
    screen/LanguageScreen.java    语言选择：可滚的语言列表（只有字，没有按钮贴图）+ 强制 Unicode 字体 / 完成
    screen/ServerListScreen.java  焦点服务端列表（骨架照原版多人游戏服务器列表）
    screen/ServerEditScreen.java  新建 / 编辑服务端（骨架照原版创建 / 编辑世界）
    screen/FocusRunScreen.java    运行台：状态、进度、日志、控制台转发；右上角图标切控制台 / 焦点视角
    screen/PluginScreen.java      插件页：磁盘与运行时两张表并一张，启停经 tick 线程；页头报加载器状态，动作后自动回读、运行中每秒轮询
    screen/SettingsScreen.java    全局设置首页（两列半宽 + 整宽完成，排布照原版设置页）
    screen/VideoSettingsScreen.java  全景开关 + GUI 缩放（改完立刻重算窗口）
    screen/KeysSettingsScreen.java   当前真正生效的按键，改键未接线就照实说
    screen/SecuritySettingsScreen.java 新建条目的默认安全值 + EULA / javaagent 两句事实
    screen/PaperSettingsScreen.java 服务端设置（Paper 项，写这台条目的 server.properties）
    screen/ConfirmScreen.java     退出游戏确认
    screen/PlaceholderScreen.java 进度条样式预览
    screen/InventoryScreen.java   物品栏 / 创造分页：4×9 一格铺真表、`<`/`>` 翻页、搜索页按序号或名字回车添进背包（见「创造物品栏接真表」）
src/main/resources/msc/           打包的原版素材与字体（见「界面素材与字体」）
src/main/resources/msc/lang/      界面词条：global.properties + <locale>.properties + languages 清单（见「界面文字与语言」）
src/main/resources/msc/registry/  从原版服务端 jar 导出的注册表（`item.json`，表头带 protocol；见「原版注册表导表实测」）
src/probe/java/dev/msc/probe/     探针插件（独立 source set，只靠本机 server/libraries 里的 paper-api 编译）
    MscProbePlugin.java           进 plugins/，开服时被 Paper 自动扫走的那个
    MscProbeHotPlugin.java        jar 留在 build/probe/，只有「载入并启用」能让它运行
src/test/java/dev/msc/            LangTest（词条读写与缺词条）、TimesTest（进位）、MinecraftVersionsTest、
                                  server/PluginJarParseTest（plugin.yml 平面解析的条数对照）、
                                  server/ServerPropertiesTunerTest（ops.json 只动自己那一行、在线模式不猜 UUID）、
                                  protocol/packet/PacketBufferTest（VarInt / string / 整数与 float/double 宽度对照表钉死）、
                                  protocol/packet/PacketChannelTest（三种帧布局与压缩阈值切换）、
                                  protocol/nbt/NetworkNbtTest（手写 hex 的 NBT 读侧，含 u16 与 varint 前缀不可混用）、
                                  protocol/chat/ComponentTextTest（组件摊平，翻不出人话的字段照摆）、
                                  protocol/play/PlayWireTest（play 包逐字段宽度与往返）、
                                  item/ItemTableTest（导出来的表能不能读、序号与名字双向索引、按 id / 名字 / 前缀 / 包含的匹配次序、读不成时留状态）、
                                  bridge/LocalPlayerGatewayTest（连不出去时的那几种拒绝各说什么话）
tools/RegistryDump.java           不进构建的量具：把服务端 jar 真跑起来（Bootstrap.bootStrap()）反射
                                  BuiltInRegistries 逐条倒表，用法见「常用命令」与「原版注册表导表实测」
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
| `title/minecraft.png` | MSC 自己的标题美术（2048x706，MINECRAFT / DRAWER CLIENT / JAVA EDITION 三段在一张图里） | 顶栏只画这一张，不再叠原版的 `edition.png`；宽钉死 200 逻辑像素，高按图里墨迹的宽高比推 |
| `title/background/panorama_0..5.png` | 1.12.2 版本 jar | panorama 必须成套，缺帧也不混 1.18 的美术；本机 1.12.2 的 `panorama_3/5` 连 zip CRC 都对不上，所以内置一份 |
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
| `languages` | 语言清单：一行一个语言文件名（可带 `.properties`，`#` 开头是注释）。语言选择页只列这里点过名的语言；清单里有、磁盘上没有的会在左下角报 `language file missing: <代码>` |
| `global.properties` | 与语言无关的令牌：品牌字（`brand.*`）、原版版权声明与右侧版本行（`footer.copyright` / `footer.version`）、进度条角标（`progress.*`） |
| `<locale>.properties` | 一门语言的界面文字（`menu.* / serverlist.* / ...`）、左下角小提示 `notice.*`、「已更改」那行 `footer.modified`，以及**它自己的显示名** `language.display`（如 `简体中文 (中国大陆)` / `English (US)`） |

查词顺序是 **当前语言 → global → 原样返回 key**。缺词条**不藏**：界面直接把 key 摆出来，同时 stderr 打
`[MSC] 缺词条: ...`，进程退出时汇总成一行 `缺词条 N 条`，所以翻漏了什么一眼可见（`Lang.misses()`）。
加一门语言 = 放一个 `msc/lang/<locale>.properties`（里面写 `language.display`），再往 `languages` 加一行；
`Lang.available()` 立刻多一项，语言选择页下次打开就有它。

主界面那个地球图标和「设置 - 语言...」现在都进 **语言选择页**（不再点击直接循环切换）：
版面照原版 —— 页头「语言...」、中间可滚的列表、列表下沿一句「翻译不一定 100% 准确」、
底部「强制使用Unicode字体」与「完成」。列表里每行**只有字、没有按钮贴图**，悬停铺一层淡白、
选中行套一圈细边；点一行立刻生效（原版也是选中即生效，不是选完再按完成），只有语言名保持母语写法。
底部那个 Unicode 开关落在 `settings.properties` 的 `forceUnicode`：开了之后拉丁字符也走 MC 位图字库
（`MscFont` 里现读，按一下下一帧就换字形），这就是原版「Force Unicode Font」的行为。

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

状态头那几行的规矩：**进度条只在有终点的活儿期间存在**（准备 / 开服 / 停服），跑完就撤，
下一次有进度才回来；撤掉之后那一行换成「最近: 最后一次动作」，带着真实耗时。就绪或停了之后挂着
一条 100% 的条子只是装饰。时长走 `Times.human`，超过 1000ms 就往前进位（`ms → s → min → h → d → m → y`），
并且**在停服那一刻冻结**，下次开服从 0 走。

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

- **Paper 开服时就扫了 `plugins/`**，并把运行中的那份重映射进 `plugins/.paper-remapped/MscProbe.jar`。
  对同一个 jar 再调 `PluginManager.loadPlugin(File)` 只会得到
  `InvalidPluginException: Plugin didn't load any plugin providers?`。所以「载入并启用」先按 plugin.yml 的
  `name` 问过 `getPlugin(String)` 再决定做什么，实话是：
  `MscProbe 服务端里已经装着并在运行，不需要「载入」——Paper 开服时就扫过 plugins/`。
- **`plugins/` 之外的 jar 能在运行中载入**：`build/probe/MscProbeHot.jar` → `已载入并启用 MscProbeHot`，
  插件列表从 1 个变 2 个，跑起来的那份落在 `plugins/.paper-remapped/unknown-origin/MscProbeHot-1793720117831.jar`。
  界面显示的 jar 路径因此可能不是用户丢进去的那个文件，列表里原样显示重映射后的路径。
- **没有 reload API**：「停用再启用」只重跑 disable+enable，类还是老的；换了 jar 要生效只能停服再起。
- 探针这一轮的计时：开服 26.5s（`Done (25.842s)!`），停服到 `phase=已停止` 约 40s，
  `等待 Server thread（tick 线程） 结束 = true`、`定点收线程 = 5 条`、log4j 后端关闭成功；
  `仍被钉住的 loader = [server]` 是内嵌的既有代价，见下一节。

## 内嵌生命周期与泄漏实测（2026-11-03，`./gradlew runServer`，日志 `spike_direct7/8.log`）

首次跑通同进程「开服 → 停服 → 进程继续活着 → 测量」闭环。原始读数：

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
- **MSC 因此不硬编码包号**：探针开服后先从服务端加载器把表抄下来，251 个号落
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
  只有 `/me` 能跑。MSC 因此开服前写 `ops.json`（`level=4`，只动焦点玩家那一行，别人的条目原样留着；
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
`LocalPlayerGateway`，其余全走生产路径 —— 条目勾了「自动加入」，attach 由开服线程做，命令与聊天从
「界面那一侧」的方法（`sendCommand` / `sendChat`）交进去。服务端是 Paper 1.21.11 build 132，
端口 25578，焦点玩家 `MscFocusPlayer`。

- **进得去**：抄包号表 251 个 → `login_start uuid = 8710a36e-c61c-3efd-9915-7317f584c2a8`（离线种子算的，
  服务端 `login_finished` 回的是同一个）→ 压缩阈值 256 → configuration → play。服务端日志原话
  `MscFocusPlayer joined the game`、
  `MscFocusPlayer[/127.0.0.1:56065] logged in with entity id 114 at ([world]55.5, 72.0, 10.5)`；
  attach 的返回值 `在 play · MscFocusPlayer entityId=114，心跳由 msc-focus-player 线程回（进 play 耗时 3104ms）`，
  整个开服 `服务端就绪，耗时 26s`。
- **READY 现在含这一步**：原先 `phase = READY` 在 attach 之前，探针读到的是
  `attached() = false` / `describe() = 还没接入` —— 那是同一个开服线程随后还要花几秒才填真的位置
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
- **开服时 ops.json 的修改时间本来就会变 —— 不是 MSC 干的**：`-Dmsc.probe.op=false` 那趟 MSC 一次都没碰
  ops 表（日志原话 `条目未勾「焦点玩家临时提权」，服务端内存与 ops.json 都不动`），文件照样从
  `09:47:16Z` 变成 `09:51:18Z`，字节数 271、内容与开服前逐字节相同 —— 写它的是 Paper 自己：
  `DedicatedPlayerList.loadAndSaveFiles()` 开服时把每份表 load 一遍再 save 一遍。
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

## 万用客户端路线（2026-11-05 与用户逐条确认）

定位仍然是**两半分开**：焦点服务端（内嵌 Paper + 焦点玩家）已经成形，这一节讲另一半 ——
能连别人开的服务器的万用客户端。第一刀要的「能用」定为**遥测档**：连得上、发得出、看得见真实读数，
**不渲染远程世界**。

### 先讲卡在哪

不是「客户端没写」，是**包号来源绑死在内嵌服务端上**：`PacketIdRegistry.read(serverLoader)` 反射的是
**进程里正在跑的那台服务端**的 `<State>Protocols` 模板，`serverLoader == null` 时 `LocalPlayerGateway`
直接拒连。这一条不解决，远程连接无从谈起。

### M0 包号表离线化（运行时 oracle + 磁盘缓存）—— 半自动，EULA 与下载一律手动

- `protocol/PacketTableStore.tablesFor(protocol, versionId, serverLoader, log)`：有 loader 就问服务端自己
  （权威）并顺手更新盘上那份；没有 loader 就读 `<msc.home>/protocol/tables-<协议号>.tsv`；两条都空手
  回一句「一张表都没有」并**不发任何包**。文件格式与探针导出的那份完全一样（首行元信息 + 每包一行
  `state / flow / hex / id / name`，UTF-8），所以手改一份丢进缓存目录也能用。
- 盘上没这张表要导：**本机已有该版本制品且 `eula.txt` 已经是 true** 才允许起一次内嵌 Paper 导表
  （`server/PacketTableOracle.autoBootBlocker` 就是这道门，两条都不动盘上的东西：不下载、不写 eula.txt）；
  门过了也不悄悄开服 —— 焦点服务端列表页最后一行那枚「导出包号表（需启动一次服务器）」点下去先弹确认页，
  用户再点一次「开服并导表」才真的起。门没过就只把缺的那一条原话写进左下角浮条，什么都不做。
- **版权与协议上 MSC 不当旁观者**（用户原话，这条不改）：导表这一步本质是开服务端，因此
  EULA 必须用户亲手同意、制品下载不偷偷发生；界面把「要开服、要等多久、下多大的东西」写在按钮气泡里。
- 焦点服务端在跑时走快路：阶段是 READY 就不起新服，直接用现成 `serverLoader` 就地抄表进缓存。
- 验收：`ProtocolProbe` 的「实时表 vs 盘上表逐包对照」+ 用「手上没有 loader」那条路读回来的表真连一次服，
  原话日志包括缓存命中否、导表耗时、导出包数、坏文件的三条分支。
  跑法 `./gradlew runProtocolProbe`；门框与真导表另跑 `./gradlew runPacketTableOracleProbe`
  （这条任务**不设** `-Dmsc.server.jar`，否则「downloads/ 里有没有这一版」这道门永远测不到）。

**已做到（2026-11-05，`./gradlew runProtocolProbe runLocalPlayerProbe`）**：
`dev.msc.protocol.PacketTableStore` 落地，取表只有 `tablesFor` 一个入口。这一趟的原话：实时读数 251 个包号
（读表 211 毫秒，缓存写了 13067 字节），冷读回来 251 个，**逐包对照 = 每个状态的个数、每个包号对应的名字
全部一致**；MSC 要发的 20 条包（login 3、configuration 5、game 12）在盘上那张表里逐个查得到号；然后用
「手上没有 loader」那条路读回来的那张表连服，login→configuration→play 全走完（收到 14972 个包、
心跳见 13 回 13、认传送 1、发命令 4、发聊天 1，服务端回话原样在日志里）。缓存不可用的三种说法也都跑了：
没导过的协议号说「不存在（还没导过）」；首行协议号与文件名对不上说「按无表处理」并返回 0 个；混着坏行的
那份「跳过 3 行读不懂的」只收 1 个 —— 方向不认识的那条丢掉，`0x00` 对 id=0 只是补零不喊，
自相矛盾的 `0x0f` 对 id=16 会喊出来并按 id 列取。焦点客户端那条生产路径同步改了：`serverLoader == null`
不再是拒连的理由，日志多一行「包号表来源 = 实时注册表（…）/ 缓存 …」，这一趟真跑的是 251 个包号 +
在 play + 命令与走动照旧，`ops.json` 盘上内容依旧没变。单测三份：`PacketTableStoreTest`（往返 / 未命中 /
坏首行 / 坏行 / 无 loader 落回缓存）、`PacketTableOracleTest`（门框三条分支，且拒绝那一步不许写 eula.txt）、
`MinecraftVersionsTest`（服务端自报的版本串认不准就返回 null，不顶默认版本）。

界面这一半同日也落了：焦点服务端列表页底部多一行铺满的「导出包号表（需启动一次服务器）」，
三条路各说一句原话 —— 服务端在跑就当场抄（不重启），没跑且两道门都过就先弹确认页再开服抄停，
门没过只报缺的那一条并什么都不做。活儿在后台线程上跑（开服抄停几十秒，界面线程不能等），
跑的时候按钮禁着、字样换成「导出包号表中」，结果那句由 `tick()` 取回后进浮条，原话同时进日志环。
`./gradlew runPacketTableOracleProbe` 那三扇门的全部门框原话 + 真导一次：251 个包号、读表 259 毫秒、
缓存 13067 字节、整趟 73 秒，跑完无 loader 读回来 `move_player_pos = 0x1d`、`player_command = 0x29`、
`hello = 0x0`。顺带修了构建脚本里的一处旧账：探针的 `msc.home`/idump/hotjar/scratch 还写死在 `build/` 下，
而 `build/` 早就换成 `build-out/`（F: 是 exFAT，那个目录卡在删除待处理状态，建子目录一律拒绝访问），
现在这些路径统一跟着 `layout.buildDirectory` 走。

### M1 远程服务器列表与遥测连接

- 数据结构**另起一份** `RemoteServerEntry`（host / port / 别名），**不塞进 `ServerProfile`**（用户确认）：
  焦点条目带着临时提权与接管逻辑，不能和远程条目串味。
- `bridge/RemoteConnection`：不碰 NMS，只复用 `ProtocolClient` + `PlaySession`。
- 界面：主界面「多人客户端」→ 列表页（`server_selection` 骨架贴图已有）摆地址、版本、延迟、MOTD、favicon；
  解析不出来的字段照实写「未解析」。
- 列表页布局照搬原版多人游戏页，三处差别都有话说：**上排四枚而不是三枚**（多出最右的「MSC通道连接」，
  备用，点进去是一页空白土块底，写着这里将来做什么）；**读数不自动发**（原版一开页就 ping，MSC 不自行碰
  陌生主机，要问就按「刷新」，问出去的也只是 status 那一次握手，不登录）；**读不出的字段照实写「未解析」**，
  连不上的那一行写服务端/系统给的原话。
- 连上之后是遥测面（照 FocusRunScreen 排布）：自己坐标与视角、附近实体位置与计数、收到的聊天、
  发命令与发聊天、会话账；页面上明写「本面不渲染远程世界」。
- 验收：连一台**不是焦点服务端**的机器（本机另起一台换端口，或局域网真机），拿服务端侧原话。

**已做到（2026-11-06，M1 前半：列表页与 status 读数）**：
`protocol/Json`（自己写的严格 JSON 读手，读不懂就抛，不返回半截结构）、`remote/RemoteServerEntry`（+`Store`，
一条一个 `.properties` 落在 `<msc.home>/remote-servers/`）、`remote/RemotePing`（把 status 回包摊成读数，
字段读不出留 null）、`ui/screen/RemoteServerListScreen` 与 `RemoteServerEditScreen` 落地，主界面「多人客户端」
那枚按钮改接 `openRemoteList()`。离屏出图逐张读过（1280x720、GUI 自动档 = 逻辑 640x360）：
四条条目（含一条故意写长的中文名、一条空别名、一条没填地址）开页全是「未解析 - 按「刷新」才发 status 查询」+
灰延迟条；按「刷新」后三行变红字 `连不上（端口没在听或被拒）- Connection refused: getsockopt`、延迟格变红叉，
没填地址那行是 `条目没填地址，没东西可问`，空列表页则是「没有远程条目 - 按「添加服务器」加一条」+
「刷新」灰着但点了有话说。「加入服务器 / 直接连接」这枚现在只喊
`remote join not wired yet - the telemetry screen is the next slice`，不假装连上；「MSC通道连接」那页写着
「未接线 - 专门的快捷联机通道，将来在这里不填条目也能连一台机器」。
顺手改了两处：左下角英文浮条原先压在底部第一排按钮上，现在由界面报一个 `noticeFloor()`（远程列表页报
按钮块上沿）；远程条目的 id 散列带上地址，别名相同的两台服不再互相顶掉文件。
单测新增三份：`JsonTest`（嵌套/转义/空容器/坏输入逐条抛、报错带字符位置）、
`RemotePingTest`（原版形状、组件树与 `contents`、`translate` 解不出时照实带 key、缺字段是 null 不是 0、
数字写成字符串不接、favicon 三种坏法都不画假图、空地址不发一个包、`127.0.0.1:25599` 真拒接那句话）、
`RemoteServerEntryTest`（往返、同名两条各占一个文件、按显示名排序、坏文件只跳这一条、端口拆法与
`[::1]:25565`）。`./gradlew test` = 128 条全过。

**已做到（2026-11-06，M1 前半补：编辑页按原版重排 + 两条输入规矩）**：
拿 MSC 的编辑页和原版 1.21.4 的「编辑服务器信息」并排看过之后，这页改成：
- **宽度收窄**成原版那一列（输入框和按钮都用 `GuiButton.FULL_WIDTH = 200`，逻辑像素），行距 31，
  整块按屏高垂直居中，不再顶在一起；「完成 / 取消」保持并排各半宽。
- **按钮名同步原版**：这页用 `common.done`（完成）与 `common.cancel`（取消）；焦点服务端那页的 `edit.save`
  也从「保存」改成「完成」，以后所有界面统一用这套叫法。
- **地址与端口拆成两栏**，端口栏存在时默认填 `25565`。
- **两栏坚决不吃全角标点**（`GuiTextField.rejectsFullWidth()`）：全角字符在 `charTyped` 那一步就丢掉，
  粘贴走 `insert` 同样逐字过滤，所以打字和粘贴都拦得住；丢过就在左下角英文浮条说
  `full-width punctuation dropped - host and port take half-width only`，不闷着不管。端口栏另加 `onlyDigits()`，
  只接数字。
- **地址里出现英文冒号就把端口栏收起来**：那一格原地换成绿色的「端口已录入」（`§a` 分节符，MC 字体符系统已做完），
  冒号删掉就恢复成输入框；冒号后面没有能读的端口时换成红色的「端口读不出 - 冒号后面要有 1-65535 的数字」。
  判定按最后一个冒号拆，`[::1]:25565` 这种带括号的 IPv6 不会被拆坏。
- **「完成」默认是暗的无效态**，三项都过了才亮：名称空 → 气泡写「先把服务器名称填上」，地址空 →
  「先把服务器地址填上」，端口有问题 → 「端口没填，或不是 1-65535 的数字」/「服务器地址里有空格 - 地址不该带空格」。点了暗着的那枚不会没反应，
  左下角给一句 `done stays dark until name, address and port all check out - see the tooltip on Done`。
  门控逻辑抽成静态的 `missingField(...)` 与 `combined(...)`，因为离屏自检没法真往输入框里打字，
  这两份逻辑得有单测直接喂字符串。
离屏出图读过三张：空条目（三栏全空、端口预填 25565、「完成」暗 + 名称气泡）、地址栏填了
`mc.example.org:25600`（端口栏收起、绿色「端口已录入」、「完成」亮）、只有名称填了（「完成」暗 +
地址气泡）。单测再加一份 `RemoteServerEditScreenTest`（门控、冒号优先、全角打字与粘贴、端口只吃数字），
`./gradlew test` = 133 条全过。

**已做到（2026-11-06，M1 前半补二：用语书面化 + 默认名 + 原版延迟贴图）**：
- **用语库书面化、官方化**（已记入长期记忆，之后所有界面文字按这条走）：远程列表页与编辑页的 tooltips
  和明文全部改写成正式表达，用词照原版术语（`先把…填上` → `服务器名称未填写`、`只吃半角字符` →
  `仅接受半角字符，全角标点将被忽略`、`按得动` → `方可提交`、`这一栏收起` → `本栏隐藏`）。
  **网络与系统给的原话不翻译**（`Connection refused: getsockopt`、`connection timed out` 照实贴），
  左下角英文 log 条不受这条影响。zh_CN / en_US / en_UK 三份同步改了 25 条。
- **新建条目的服务器名称预填 `Minecraft Server`**（`remoteedit.default.name`，语言无关，放 `global.properties`）：
  这个名字已被占用就依次试 `Minecraft Server (1)`、`(2)`，取第一个没被占的，由
  `RemoteServerEntry.uniqueDisplayName(base, existing)` 算；比的是原样字符串，只差大小写算两个名字。
  出图两张为证：空目录 → `Minecraft Server`；目录里已有同名条目 → `Minecraft Server (1)`。
- **延迟格改用原版贴图**，不再自己画柱子：`ping_1..ping_5.png`（各 10x8）、`ping_unknown.png`、
  `pinging.png`（10x39 = 五帧竖排，每帧占 8 行、第 8 行是帧间那一条近透明的分隔，最后一帧只剩 7 行，
  取源矩形时按纹理高度夹住）。分档门槛照原版（&lt;40ms 五格、&lt;80 四格、&lt;120 三格、&lt;160 两格、其余一格），
  档位号直接当 `ping_N` 的下标。状态：没查过 / 连不上 = `ping_unknown`（原版就是这么处理未知延迟的，
  这两种情况第二行本来就长得不一样——一句「未解析」，一句服务端原话）；这一条的查询还在后台跑 =
  `pinging` 逐帧动画（一秒一轮），同时第二行写「查询中」。
  出图两张为证：开页未查 = 两行 `ping_unknown` + 「未解析」；按「刷新」后 = 没人听的端口那行已回到 `ping_unknown`
  + 红色原话，只接话不回的端口那行还在转 `pinging` + 「查询中」。
  顺手清掉一处谎话：`refreshPending` 那行注释写着「按钮字样换成查询中」，代码其实没做，现在改成说明真实行为。
  单测加 `RemoteServerListScreenTest`（原版门槛逐档、档位号对应哪张贴图、五帧轮播不读到纹理外）与
  `RemoteServerEntryTest` 两条默认名用例，`./gradlew test` = 133 条全过。
  **未做到**：`ping_1..ping_5` 那几张当时只在单测里核对过下标，还没对着一台真会回 status 的机器画出来过；
  这一条已经补上，见下面「M1 前半补三」。

**已做到（2026-11-06，M1 前半补三：公布数据气泡 + 服务端名 + 双击单条刷新 + 不可回退弹窗 + 全程序书面化）**：
- **鼠标指向延迟格那一侧，气泡摊开服务端公布的原始数据**（`published(...)`）：版本、公布的服务端软件、
  公布的协议版本号、公布的人数、公布的玩家名（最多列 8 个，多了省略）、往返延迟、公布的描述；没查过写
  「未解析 - 点击「刷新」后发送 status 查询」，查失败写服务端/系统给的原话。一行两格各管各的：左半截仍是
  条目自身的说明，右半截（`STATUS_ZONE`）才是读数，两个气泡不会互相顶。
- **ping 成功的人在人数底下那一行看到服务端名**（`softwareLine(...)`，画在延迟条左边）：`服务端 Paper`；
  回包没公布就是 `服务端未公布`，不猜。认品牌的表在 `RemotePing.KNOWN_BRANDS`，优先读 `metadata` 里的
  `software`/`brand`，其次看 `version.name` 前缀，裸版本号判为 `Vanilla`，认不出来留空 —— 只照实报服务端
  自己公布的那一个词，不做延伸推测。
- **双击条目只重问这一条**，点「刷新」仍是全表重问。`Window` 只派发 `GLFW_PRESS`，没有双击事件，
  所以判定在界面里做（`isDoubleClick(...)`：同一行、400 毫秒内第二次按下）；`refreshOne` 只清这一条的读数、
  只把这一条摆成查询中、只起一个后台线程，左下角英文条说 `status query sent for %s - only this entry is
  re-queried`。
- **不可回退的操作统一走红色「警告!」弹窗**（`ConfirmScreen.danger(...)`）：标题「警告!」红字，内容「此操作
  不可逆，是否继续?」红字，底下「取消」「继续」并排（危险态下「继续」在右，常规确认态仍在左，两种态的按钮
  各占半宽）。接上的地方：远程列表删条目、焦点服务端列表删条目、登出、按键页六枚单键恢复与「全部恢复」、
  Paper 设置页清存储、存储页「全部重置」与每一行的重置。顺带修了两处：确认页点「继续」后界面没弹出去
  （现在由 `continuePressed()` 统一 `window.pop()` 再回调，存储页导出回调里那枚重复的 pop 一并删掉）；
  `remotelist.protocol.unknown` 代码里在引用、三份语言文件都没有这条（缺词条），补齐。
- **全程序口语化明文与词条书面化**：语言文件改 15 条、Java 内联字面量改 28 处。`开服` → `启动服务器`、
  `没在跑` → `未运行`、`抄` → `读取/导出`、`不摆` → `不显示`、`照实` → `如实`、`没东西可问` →
  `无可查询内容`、`顶掉` → `覆盖` 等；**网络与系统给的原话不翻译**（`connection timed out`、
  `Connection refused: getsockopt` 照实在「 - 」后面贴出），左下角英文 log 条不受这条影响。
- **修了一处界面撒谎**（读图读出，不是测出来的）：`Tooltips` 遇到被压住的气泡会直接 return，于是点击那一行
  之后气泡的文字冻在旧话上（还写着「未解析」），而那一行本身已经变成拒接原话。现在压住的只是这一枚的计时，
  内容照样跟着读数换。
- **核对方式**：本机起了一个一次性的 node status 应答端（`127.0.0.1:25591`，按原版 framing 回 Paper 形状的
  status 包），造三条目（公布数据的 / 端口没人听的 / 未填地址的）离屏出图七张逐张读过 —— `服务端 Paper` 挂在
  `7/100` 底下、五格绿延迟条、公布数据气泡（版本 `Paper 1.21.4-1000`、协议 774、玩家名 Steve、Alex、Notch、
  往返延迟 0 毫秒、描述照贴）、双击只让 B 行转「查询中」而 A/C 仍是「未解析」、红色「警告!」弹窗、
  选中 → 删除 → 继续 三步只干掉那一条且左下角回 `deleted B 没人听的端口`。**`ping_1..ping_5` 至此才算真画出来过**。
  `./gradlew test` = 137 条全过（新增 `TooltipsTest` 两条、`RemotePingTest` 两条）。

**已做到（2026-11-06，M1 前半补四：焦点服务端对外公布 PaperFocus）**：
- 目的：远程列表 ping 到本机时，那一行要能和外面随便一台 Paper 分开。服务端公布的牌子从 `Paper` 改成
  **`PaperFocus`**，`version.name` 于是变成 `PaperFocus 1.21.11`。
- 这条路只有一处可改，而且是实测出来的：status 里那行名字是 Paper 现场拼的
  （`PaperServerListPingEventImpl` 构造 = `getServerModName() + " " + getServerVersion()`，javap 确认），
  前一半只读 `io.papermc.paper.ServerBuildInfo.brandName()`，那个实例又被
  `ServerBuildInfo$1Holder.INSTANCE` 这个 `static final Optional` 缓存着。三条更体面的路都堵死：
  记录分量反射写不进去（实测 `IllegalAccessException: Can not set final ... field`）、
  `java.util` 没开给反射（实测 `InaccessibleObjectException`，动不了 Optional 里面那一格）、
  改 jar 里的 manifest 等于动别人下载的成品。剩下的只有 `EmbeddedPaperHost.publishFocusBrand()`：
  按 `getRecordComponents()` 原样重建一份实现，只把 brandName 换成 `PaperFocus`，再用 Unsafe 越过
  `final` 写回那个静态字段。`brandId` 与其余分量原样 —— Paper 内部认自己还是 Paper，变的只有对外那个词。
  改不动就照实说没改成，不假装生效。调用点在 `ServerInstance` 就绪之后那一串日志里，同一进程起第二台时
  不重复改，日志会写「已是 PaperFocus」。
- 客户端这一侧跟着改了两处：`RemotePing.KNOWN_BRANDS` 认 `PaperFocus`，并且**牌子匹配改成取最长的那个**
  —— 原来是命中前缀就返回，`PaperFocus 1.21.11` 会被 `Paper` 抢先认走，那样区分等于没做
  （顺带 `Leaves` 不再被 `Leaf` 顶掉）。
- 实测读数（`./gradlew runServer`，Java 21；原始日志 `build-out/brand-run.log` 第 72-74 行）：
  `服务端公布的牌子: Paper -> PaperFocus（实例 io.papermc.paper.ServerBuildInfoImpl，缓存字段 Holder.INSTANCE）`、
  status 回包原话
  `{"description":"MSC 服务器运行模式","players":{"max":20,"online":0},"version":{"name":"PaperFocus 1.21.11","protocol":774}}`、
  MSC 自己读出来 `读出来的牌子 = PaperFocus | version.name = PaperFocus 1.21.11 | 人数 = 0/20 | 失败 = null`。
  **说清边界**：改的只有对外公布的那个词。控制台 `/version` 仍报 Paper 自己的构建行
  （`This server is running Paper version 1.21.11-132-ver/1.21.11@c5eb079`），`Bukkit.getVersion()` 也没变 ——
  那两处是构建信息，不是「服务端名称显示」，跟着改就是撒谎。
- 单测在 `RemotePingTest.readsOnlyTheSoftwareTheServerPublished` 里加了四条：`PaperFocus 1.21.11` → `PaperFocus`、
  `Paper 1.21.11` → `Paper`、`Leaves 1.21.4` → `Leaves`。`./gradlew test` = 138 条全过。
- 顺手补了上一轮书面化漏掉的中文分隔点：`src/main/java` 里还有 29 个 `·`（探针日志、焦点玩家的状态行、
  `[焦点·接管]` 那类标签、`ProcessPanel` 与 `PluginJar` 的行），全部换成半角 `-`；
  `LocalPlayerProbe` 里按 `焦点·接管` 匹配日志的那处跟着一起改。
  守卫也补了一条：`LangTest.noChineseBulletSeparatorInSource` 扫源码，`·` 再出现就红。

**已做到（2026-11-06，M1 前半补五：MSC 自己的界面与日志加一行 MSCFocus 版本）**：

- 先量功能占比，用它决定要不要改名（用户 2026-11-06：「查看 paper 的功能占比，如果极高则是 PaperFocus，
  如果不太高则是 MSCFocus」）。跑起来的服务端加载 9,983 个类（`net/minecraft` 7,213、`org/bukkit` 935、
  `ca/spottedleaf` 870、`io/papermc` 835、`com/destroystokyo` 66、`org/spigotmc` 11），
  MSC 自有 111 个类 / 22,550 行，其中玩法逻辑 0 行；MSC 对服务端运行时的改动只有三处 ——
  内嵌宿主（类加载与生命周期）、`ServerBuildInfo` 那一个静态字段、`ExitPatch` 只替换 `System.exit`。
  约 1:90，按上面那条判据算「极高」，所以对外公布的牌子**保持 `PaperFocus`，不改叫 MSCFocus**。
- 普通客户端 F3 那一行的来源也确认了：那一行读的就是服务端在 configuration 阶段原样发过去的字符串，
  实测发出去的是 `0a 5061706572466f637573` → `PaperFocus`（`build-out/visible-run3.log` 第 104 行），
  所以它从补四起就已经跟着变了。**边界**：原版 F3 那一行只装得下服务端自报的一个字符串，服务端加不了第二行；
  `/version` 与 `Bukkit.getVersion()` 是 Paper 的构建信息，改它要动第三方 jar，没动。
- MSC 这一侧新增的一行是 `MSCFocus 版本 <MSC 版本> - 内嵌服务端 <牌子 版本 构建号> - 协议 <号>`，三段各有来源：
  MSC 版本读 `msc-version.properties`（`dev.msc.util.BuildInfo`，这一轮从 `dev.msc.client` 挪过来 ——
  服务端模块要读它，不能让 `server` 反向依赖 `client`）；服务端那三段由 `EmbeddedPaperHost.publishedBuild()`
  从 `ServerBuildInfo` 的 `brandName` / `minecraftVersionName` / `buildNumber` 三格读，
  不从 `Bukkit.getVersion()` 那种整串里猜；协议号取 `MinecraftVersions.DEFAULT`。
  读不到就写「未取到」，不拿条目里的目标版本冒充跑起来的东西。
- 落点三处：`ServerInstance` 就绪后那条日志、`ServerRunMain` 无界面探针里同格式的一行、
  `FocusRunScreen` 顶部第 6 行（摆在分面之前，控制台面与焦点视角面都有）。日志保持固定中文，
  界面走词条 `run.focusbuild` / `run.focusbuild.unknown`（三份语言文件各一条）。
- 版面代价照实说：顶上那一叠从 5 行变 6 行，`FocusRunScreen.BODY_TOP` 由 94 抬到 104，日志框少一行。
  两面都离屏出图读过：`build-out/ui-focusbuild-console.png`、`build-out/ui-focusbuild-focus.png`，没有压线。
- `./gradlew test` = 139 条全过（`LangTest` 的字面量 key 守卫覆盖新词条）。
  **还没抓到的**：真开服后那一行的原始读数（带构建号 132 的那版）—— 服务端目录锁被使用者自己起的
  MSC 窗口占着，探针进不去；等锁空出来跑 `./gradlew runServer` 补抄。


### M2 加密握手 + 正版会话（聊天签名**暂后**，不是搁死）

- `encryption_request` → RSA 公钥校验 → 共享密钥 → AES/CFB8 装上 `PacketChannel` → `encryption_shared` →
  `sessionserver.mojang.com/session/minecraft/join`；把已有的 `auth/MicrosoftAuth` token 接进协议。
- 失败原因逐条照实：无会话 / 服务端要求加密 / token 过期 / 公钥校验不过。
- 这一阶段不做签名链，`player_chat` 尾巴那 38 字节继续照实报「未解」；服务端在强制签名的服上怎么对待
  自己发的话，读数原样摆出来，不圆。**签名排在 M2 之后要做**（用户 2026-11-05：「暂时不考虑」，不是放弃）
  —— **已做到**，见下面「档案钥匙与消息签名实测（2026-12-02）」一节。
- 验收：先连一台 `online-mode=true` 的本机服拿 `login_success`；公网服由用户指定地址，MSC 不自行碰陌生主机。
  （**已达成**：`login_success` 的现名是 `login_finished`，下面 2026-12-02 那条验收记录就是它。）

**已做到（2026-12-02，M2：加密握手 + 真实会话）**：

- `protocol/crypto/LoginCrypto`：RSA/ECB/PKCS1Padding 送 16 字节共享密钥与 challenge、
  AES/CFB8/NoPadding（key=IV=共享密钥）覆盖**整条流，含帧长 varint**、验证哈希走
  `BigInteger(SHA-1(serverId ++ secret ++ 公钥 DER)).toString(16)` —— 负号保留、前导零不补。
- `packet/PacketChannel.enableEncryption(secret)`：装上之后收发两侧都先解密再拆帧，与压缩叠在同一条流上。
- `protocol/ClientSession`（离线 / 正版 / Drawer 三种身份，各带「该问哪台会话服务器」）与
  `protocol/SessionServer`（`/session/minecraft/join`、`/hasJoined`；body 形状照 authlib 7.0.61，
  `selectedProfile` 出的是**无连字符串**）。
- `protocol/ProtocolClient`：`encryption_request` → 解出公钥 → 要会话验证就先 join，认了才把密钥往外发 →
  `key` → 装 AES → `encryption_shared`。`login_finished` 之后补 `login_acknowledged` 与 `client_information`
  （1.20.5+ 的语言/视距/聊天可见性/主手/粒子档位，全部是 `-Dmsc.protocol.*` 可改的参数）；
  login 与 configuration 两处的 `cookie_request` 都回 `cookie_response`。
- `auth/Identity` 把设置页那一档与本机存着的账号拼成一条身份：远程列表页走 `fromSettings()`，
  MSC 通道房间固定走 `drawerRoom()`。协议层与连接层都不读 `GlobalSettings`，单测直接喂一条身份进来。
- 遥测页多两行读数 ——「本次身份」「加密握手」，后者按语义上色（装上 AES 才绿，未加密 / 公钥读不出 /
  会话服务器不认都是红）；没连过时两行是「未指定身份 / 未加密」。顺手给这一页也报了 `noticeFloor()`，
  左下角浮条不再咬掉「延迟探测」那枚按钮。
- 边界照实：手上没有会话凭据就不去敲会话服务器，直说「服务端要求正版会话验证，而本次身份是离线身份」；
  聊天签名仍未做，强制签名的服务端会把 MSC 发的话丢掉；`reset_chat` / `server_links` / dialog / transfer 仍未回。
- 验证：`LoginCryptoTest` 7 条（其中一条把真 Paper jar 的 `net.minecraft.util.Crypt.digestData` 当 oracle
  逐字符对哈希）、`PacketChannelTest` 10 条（新增整帧密文、对面来的密文帧、加密叠压缩三条）、
  `OnlineLoginHandshakeTest` 3 条（进程内假在线服走完 hello→key→压缩→login cookie→acknowledged→
  client_information→configuration cookie→finish configuration）、`SessionServerTest` 5 条、
  `ClientSessionTest` 5 条。`./gradlew test` = 172 条全过。
- 修：`DrawerServerMain.yggJoin` 原先只接 `selectedProfile` 是对象（带 `id`）的形状，authlib 7.0.61 发的是
  **无连字符串**，两种现在都吃。
- 验收探针 `protocol/OnlineLoginProbe`（`./gradlew runOnlineLoginProbe`）：身份、目标、留场秒数、聊天内容
  全在命令行上给，探针**不读设置页、不碰本机存着的账号**；走的就是界面「加入服务器 / 直接连接」那条
  `RemoteConnection.join` 生产路径，把 MSC 自己看到的每一行原话打出来。

**已做到（2026-12-02，M2 端到端验收：本机 `online-mode=true` 的 Paper 上真拿到 `login_finished`）**：

台子全在 `build-out/online-accept/`（gitignore 内）：Drawer API 单开一个 `drawer.home`，
自己的 `drawer.db` 与 yggdrasil 密钥，注册并登录一条一次性账号 `mscprobe`；Paper 1.21.11-132 按
`server.properties` 里 `online-mode=true`、`server-ip=127.0.0.1`、`server-port=25599` 起，
挂 `-javaagent:authlib-injector-1.2.7.jar=http://127.0.0.1:8765`。两条身份各跑一次，原始日志是
`probe-drawer.log` / `probe-offline.log`。重跑要先把两样起回来（patched paper jar 不是自足的，
`cp.arg` 那份由 `mkcp.sh` 从 `server/libraries/**/*.jar` 生成，路径得是正斜杠，反斜杠在 argfile 里会被吃掉）：

```
./gradlew drawerServer -Ddrawer.home=E:/MSC/build-out/online-accept/drawer-home        # DRAWER_PORT / DRAWER_BIND 可改
java @build-out/online-accept/cp.arg "-javaagent:%USERPROFILE%/.msc/authlib-injector.jar=http://127.0.0.1:8765" \
     org.bukkit.craftbukkit.Main --nogui                                              # 工作目录是 build-out/online-accept/server
./gradlew runOnlineLoginProbe -Dmsc.probe.identity=drawer -Dmsc.probe.name=mscprobe \
     -Dmsc.probe.uuid=… -Dmsc.probe.token=… -Dmsc.probe.api=http://127.0.0.1:8765      # 一次性账号，重新注册即可
```

- **Drawer 身份 —— 进了 play**。`hello` 回 162 字节 DER 公钥（模数 1024 位）+ 4 字节 challenge、
  `shouldAuthenticate = true`；MSC 算出的验证哈希 `serverId = -62d0e31b554169d789f78b6d2154ff2a2eb096d1`
  （负号留着），拿去 `/session/minecraft/join` 回 **HTTP 204 认了**，才把 RSA 包往外发；
  AES/CFB8 装上之后日志里每一帧都是「原始帧（密文）+ 解密后原文」两行；`login_compression` 阈值 256；
  `login_finished` 服务端算出的 uuid = `6894961d-571b-45d6-90bd-1a321878dca5`、名字 `mscprobe`，
  和 MSC 发的那一份逐字符一致。服务端那侧同一时刻的话：
  `UUID of player mscprobe is 6894961d-…` / `mscprobe joined the game` /
  `mscprobe[/127.0.0.1:52488] logged in with entity id 23 at ([accept]-59.5, 63.0, 41.5)`。
  客户端读数：进 play 耗时 4327ms，留场 8 秒收 6498 个包，心跳 见8/回8，传送 见1/认1，
  本端报到的位置与服务端锚点同一坐标，收聊天 2 条。
- **离线身份 —— 拦住，不冒充**。同一个 `hello` 要求会话验证，MSC 直接停下：不去敲会话服务器、
  不拿离线身份装正版，`加密 = 要会话验证，MSC 手上没有凭据`，`join` 返回把这句原话带回去；
  服务端那侧只留下一行 `mscprobe (/127.0.0.1:52554) lost connection: Disconnected`。
- **验收量出的新边界：聊天签名**。签名链没做 → profile 里没有公钥 → 服务端
  `Failed to update secure chat state for mscprobe: 'Chat disabled due to missing profile public key.
  Please try reconnecting.'`，MSC 这边收到的就是那条红字系统消息
  `聊天[2] [translate:chat.disabled.missingProfileKey]` —— 这句没翻译、原样摆出，正是「提前说清的三条风险」
  第 3 条预言的那个「连上了但话没送达」中间态。**下一刀是 profile key + 消息签名**，不是区块渲染
  （代码那一刀已落地，见「档案钥匙与消息签名实测（2026-12-02）」；这条红字在这台验收服上的反应
  **没有重跑**——它要的钥匙签章来自那台服认得的 services 私钥，一次性 Drawer 账号那侧我没造过钥匙签发链，
  所以只当协议层自证过，不说它已经把这条红字消掉了）。
- 两处规矩照实：`eula=true` 由这次验收在临时目录里自己写上（项目规矩是 EULA 只能人工接受，
  同一版 Paper 在 `E:/MSC/server/eula.txt` 早已人工接受过）；服务端 classpath 复用本机已经下好的
  `server/libraries`，验收过程没有下载任何东西。
- 顺手修掉验收时看漏的两处：`DrawerServerMain` 原先 `HttpServer.create(new InetSocketAddress(port), 0)`
  把账号 API 听在**所有网卡**上，而现在改成默认只听 `127.0.0.1`（这台 API 只服务本机那台
  authlib-injector；确实要让局域网另一台机器也走它，显式设 `DRAWER_BIND`，解不出地址就直接报错不起）；
  启动那行原先打 `db=E:\MSC\drawer.db`，是 `Path.of("drawer.db").toAbsolutePath()` 按当前目录算的，
  和真正用的 `<drawer.home>/drawer.db` 对不上——现在报的是实际打开的那个文件。
- 还修一处测试脆性：四条「这台机器没开服」的用例原先钉死 `127.0.0.1:25599`，正是验收那台 Paper 占的号，
  台子一起四条同时红（`RemoteConnectionTest` 两条、`RemotePingTest`、`LocalPlayerGatewayTest` 各一条）。
  现在向系统要一个刚释放的回环临时端口（`dev.msc.util.DeadPort.free()`），上面这轮 172 条全过就是
  **Paper 仍监听着 25599 时**量出来的。换完监听的 Drawer API 又把 Drawer 身份那条路跑了一次：
  join 204、AES 装上、`login_finished` 的 uuid 逐字符一致、进 play 806ms（包号表缓存热了，比首跑快）。

### M3 版本策略：只做已验证的窄带

- 只声明 1.21.x 里实测过的档；其余一律「未登记，不猜号」并把已登记的列出来（话术现成）。
- `VERIFIED_PLAY_LAYOUTS` 每扩一档都要配一次真连接验收，不写「理论上支持」。

### M4 远程区块解析与世界渲染 —— 渲染不排期，解码已开一刀

渲染强依赖方块/物品贴图与模型资产；按既定规矩素材由用户准备与修复，MSC 不代做、不转码、不分发。
**但「把线上字节解成能读的字段」这一层不需要任何素材**，所以它先走：实体与方块状态的解码见下面
「实体与方块解码实测（2026-12-02）」与「钉回基准与读数的算术核对（2026-12-02 第二刀）」两节。
区块调色板（`section_blocks_update` 里的 palette）与
`ItemStack` 的解码仍未开工，渲染本身照旧不排期。

### 提前说清的三条风险

1. 遥测面容易被当成半成品客户端 —— 界面文案要直说这是遥测，不画假画面。
2. 首连远程服可能触发导表：慢、要开服、可能要先下制品，这一切都得在用户同意之后才发生。
3. 只做加密不做签名期间，在强制签名的服务器上会留下「连上了但话没送达」的中间态 —— 靠读数暴露，不靠掩盖。

## 实体与方块解码实测（2026-12-02，`./gradlew runProtocolProbe`，原始日志 `build-out/probe-entity.log`）

万用客户端的下一层：`dev.msc.entity` + `dev.msc.block` + `PlayWire` 的实体/方块读法，接进 `PlaySession`。
形状全部从 `server/versions/1.21.11/paper-1.21.11.jar` 的 `javap -p -c` 现量，不照 wiki 记忆写。

- **两条最容易写错的规则，都由 jar 定**：
  `VecDeltaCodec`（`TRUNCATION_STEPS = 4096.0`）里某一轴的短整数是 **0** 表示「这一轴没动」，
  原值一个比特都不改 —— 写成「加 0」会把坐标量化到 1/4096，几十包之后玩家被吸到格网上；
  非零那几轴是「基准先乘 4096 取整，再加增量，再除回来」，基准本身也被量化一次。
  角度是三枚字节，`Mth.unpackDegrees` = 字节 × 360 ÷ 256，是**方位不是差值**，所以覆盖不累加。
- **`set_entity_data` 只量过宽度的序列化器才敢读**。`EntityDataSerializers` 里每一档都注明量法：
  `Rotations` 是三枚 float（`c28000004280000042000000` = −64/64/32°，不是三枚字节）、
  `OPTIONAL_BLOCK_STATE` 是一枚 varint（0 = 空，不是 bool+varint）、
  `OPTIONAL_LIVING_ENTITY_REFERENCE` 是 bool + 16 字节 UUID。没量过的一律不在表里，
  撞上就**停下并报「停在哪个号、还剩几字节」**，绝不往下猜 —— 猜中一次之后每包都读歪，比不读难查得多。
- **本机 Paper 1.21.11 验过一遍**（内嵌起服，端口 25577，不碰 25565）。一轮 play 窗口收到 12678 个包，
  `add_entity` 119、`move_entity_pos` 2485、`move_entity_pos_rot` 2141、`move_entity_rot` 78、
  `rotate_head` 2926、`set_entity_motion` 2999、`remove_entities` 6、`set_entity_data` 445，
  每一类的第一包日志里的**剩余未解字节都是 0**；结束读数 `实体 在场 113 / 见 119`，
  全程没有一条「对不上号的位移」，也没有一条「这个号不在场」——说明位移的累加基准没跟丢。
- **两枚序列化器号被真帧钉死**。`set_entity_data` 原始帧 `0d + 00612e090341a0000010007fff`：
  `2e`=实体 46、`09 03 41a00000`=索引 9 用序列化器 **3** 读出 20.0（`DATA_HEALTH_ID` 是 float）、
  `10 00 7f`=索引 16 用序列化器 **0** 读出 127（byte）、`ff` 收尾。
  这与从 `EntityDataSerializers.<clinit>` 的注册顺序数出来的 0=BYTE、3=FLOAT 对上，
  不再是「静态初始化读不出来只能按顺序推」的孤证。
- **`add_entity` 那一帧逐字节能数**：`32`(50 字节) + `00`(包号) + `0136`(实体 54) +
  16 字节 uuid + `9601`(类型 150) + 三枚 double + `00`(LpVec3 零向量) + `00 61 61`(三枚字节角) +
  `00`(data)。加起来正好 50，所以「剩余未解字节=0」不是巧合而是把这包的字段表钉住了。
  注意 1.21.11 的 `add_entity` **不带着地位**，所以 `Entity` 不猜着地与否，等第一个 `move_entity_*` 带来。
- **表空的时候只报数字**。`方块状态表未命中：…blockstates-774.tsv 不存在（还没灌过表）`、
  `实体类型 #150（表里没有）` 是这一轮日志的原话 —— 类型号与状态号是真的，名字没有就是不写。
  灌表那一步（从运行中的服务端抄 `EntityType.REGISTRY` / `Block.BLOCK_STATE_REGISTRY`）还没做。
- **这一轮没验到的**：`block_update` 整轮 0 个包（安静世界没有方块变动），所以它的形状只有 jar 证据
  （`ClientboundBlockUpdatePacket` 的 `STREAM_CODEC` 是 `StreamCodec.composite(BlockPos.STREAM_CODEC, …,
  ByteBufCodecs.idMapper(BLOCK_STATE_REGISTRY), …)` —— 合成就这两段，没有别的字段，
  所以「8 字节 long + varint 状态号」是钉死的，不是漏读了尾巴）与单测里手拼的帧，
  真服的一帧要等有人改方块再补；`update_attributes`、`entity_event`、
  `set_equipment`、区块 palette、`ItemStack` 解码都还没动。
- 界面：遥测面原来那行「实体读数」不再是包计数，改读 `PlaySession.entitySummary()`
  （在场/见/别/位移包/位移带视角/头向包/钉回/数据，以及数据包**逐包累计**的收尾情况），
  下面新增一行「方块与表」。
  数据包的停档必须逐包数：只看第一包会把「四百包全卡在同一个序列化器上」藏起来，
  所以 `ClientEntities` 记 `clean/stalled/truncated` 与「停在哪个号各几次」，读数原话摆出来。
- `212` 条单测全绿（新增 `EntityTest` 12、`BlockStatesTest` 7、`EntityTypeNamesTest` 4、
  `PlayWireTest` 13 条实体/方块帧用例，外加 `PacketBufferTest` 已有的 15 条 block pos/LpVec3 往返）。
  实体与方块的用例钉的是**手算出来的具体数**（1.50244140625 = 6154/4096），不是把实现里的公式再抄一遍。

## 钉回基准与读数的算术核对（2026-12-02 第二刀，原始日志 `build-out/probe-sync.log`、`build-out/probe-sync2.log`）

上一条「没验到」里的 `entity_position_sync` 这一刀补上了，顺手把实体表的跨线程读和读数口径查了一遍。

- **`entity_position_sync`（包号 0x23=35）是绝对位姿，不是又一包增量**。
  jar 里 `ClientboundEntityPositionSyncPacket` = `record(int id, PositionMoveRotation values, boolean onGround)`，
  `PositionMoveRotation` = (Vec3 position, Vec3 deltaMovement, float yRot, float xRot)，
  `Vec3.STREAM_CODEC` 走 `readDouble`×3 —— 所以 1+24+24+4+4+1 = **58 字节**，
  与现场帧 `载荷 58 字节` 一字不差。之前 MSC 只计数不解析，等于**传送之后累加基准还是旧的**：
  每一枚 `move_entity_*` 都拿传送前的坐标当参照，越跟越偏。现在 `Entity.teleport` 覆盖位姿与速度，
  之后的 1/4096 增量从新基准往上加（`EntityTest.positionSyncOverwritesInsteadOfStacking` 钉的是
  100.25 → (round(100.25×4096)+10)/4096 = 100.25244140625）。
- **`entity_position_sync` 不带头向**（`PositionMoveRotation` 只有 yRot/xRot），所以 `teleport` 不动 `headYaw`，
  等下一个 `rotate_head` —— 拿身体角冒充头向是猜。
- **两轮现场里它都是发给别的实体的**：`probe-sync.log` 首轮那帧是实体 34（login 的 playerId=67）、
  `probe-sync2.log` 首轮那帧是实体 17（playerId=80），结束读数里**没有**「自身钉回」——
  自己的位姿服务端用 `player_position` 给。`reanchor` 那条自己那号的分支因此**没被现场触发过**，
  按传送兜底留着，代码注释里写明了这一点，不算已验证路径。
- **实体表是跨线程读的，之前没锁**。包在连接自己的泵线程写，界面每半秒在 EDT 上调
  `ClientEntities.summary()/all()/busiest()`。把 `synchronized` 摘掉跑三轮 `EntityTest`，
  三轮全崩在 `List.copyOf(LinkedHashMap.values())` 抄到一半：
  `ArrayIndexOutOfBoundsException: Index 29 out of bounds for length 29`（换个时机就是 CME），
  界面那一行就成了「读数刷不出来」。现在碰 `byId`/`recent` 的方法一律带锁，测试把这条钉住。
- **`rotate_head` 原来根本不计数**。读数里那个「转头」数的是带视角的 `move_entity_*`，
  而 `rotate_head` 一轮就 3502 包却没进任何计数 —— 拆成「位移带视角」与「头向包」两档。
- **`block_update` 的形状由 jar 钉死**（见上一条的 `StreamCodec.composite` 只有两段），
  但两轮探针仍是 0 个包：安静世界没人改方块。要拿真帧得往 `E:\MSC\server` 的世界里放方块，
  那会动用户的存档 —— 等用户点头再做。
- **自己那号不该算「对不上号」**：服务端不给自己的 `add_entity`，所以本表里没有自己这一条。
  `login` 一到就把 `playerId` 告诉 `ClientEntities`，发给自己的钉回不再报成缺陷
  （`ClientEntities.selfId`）。
- **探针现在把界面那两行原样打出来**（`ProtocolProbe`：`实体 在场 …` 与 `未收到 block_update - …`），
  不点开窗口也能核读数不是只写在界面上的话。
- **读数与服务端自己的包数能对上账**（`probe-sync2.log` 一轮，13423 个包）：

  | 读数 | 值 | 计数表里的来源 |
  | --- | --- | --- |
  | 在场 / 见 | 134 / 134 | `add_entity=134`（无 `remove_entities`，故 `别 0`） |
  | 位移包 | 5081 | `move_entity_pos=2562` + `move_entity_pos_rot=2519` |
  | 位移带视角 | 2630 | `move_entity_pos_rot=2519` + `move_entity_rot=111` |
  | 头向包 | 3502 | `rotate_head=3502` |
  | 钉回 | 421 | `entity_position_sync=421`，且**没有一条「对不上号的钉回」** |
  | 数据 | 453 | `set_entity_data=453` = 到 0xFF 收尾 451 + 停在序列化器 18 的 2 |

  453 包里只卡 2 包、且**都卡在同一个号 18** —— 按 `<clinit>` 数出来的注册顺序，18 = `VILLAGER_DATA`
  （`VillagerData.STREAM_CODEC` = `holderRegistry(VILLAGER_TYPE)` + `holderRegistry(VILLAGER_PROFESSION)`
  + `VAR_INT` 三枚 varint）。`holderRegistry` 具体写什么还没量实（`ByteBufCodecs` 里那枚 invokedynamic
  的 lambda 体在 jar 里追不下去），所以**没往表里加**：宽度没量过就填数，等于把后面每一项都读歪。
- **这一轮仍然没验到的**：`block_update` 真帧（同上）、`update_attributes`（225 包）、
  `entity_event`（52 包）、`set_equipment`（29 包）、区块 palette、`ItemStack`。
- `219` 条单测全绿（`EntityTest` 18、`PlayWireTest` 33、`BlockStatesTest` 7、`EntityTypeNamesTest` 4）。

## 档案钥匙与消息签名实测（2026-12-02，正版协议的下一刀）

M2 验收量出来的那条边界（红字 `chat.disabled.missingProfileKey`）现在补上了：`dev.msc.protocol.chat`
= 档案钥匙 + 签名链，`auth/MicrosoftAuth.fetchProfileKey` = 取钥匙的那次 HTTPS。形状仍是
`server/versions/1.21.11/paper-1.21.11.jar` 与 `server/libraries/com/mojang/authlib/7.0.61/*.jar`
现量（`javap -p -c`，字符串常量在 `BootstrapMethods` 里就得 `-v`），两路独立量法逐字节一致。

- **算法是 RSA-2048 / SHA256withRSA，不是 Ed25519**。`net.minecraft.util.Crypt` 里
  `SIGNING_ALGORITHM = "SHA256withRSA"`、`SIGNATURE_BYTES = 256`，整个 `net/minecraft/**` 搜不到
  `Ed25519` 的字符串——1.21.11 早已把 1.19~1.19.3 那一段 Ed25519 换回 RSA。按记忆写 Ed25519 就是白写。
- **取钥匙**：`POST https://api.minecraftservices.com/player/certificates`，**空 body**，头是
  `Authorization: Bearer <access token>` + `Content-Type: application/json; charset=utf-8`
  （根地址与头都来自 authlib 7.0.61：`YggdrasilEnvironment` 的生产 servicesHost 和
  `MinecraftClient.postInternal` 的字节码）。回话取 `keyPair.privateKey`（PKCS#8）、
  `keyPair.publicKey`（X.509，RSA-2048 实测 294 字节 DER）、`publicKeySignatureV2`
  （缺它才回落 `publicKeySignature`）、`expiresAt`、`refreshedAfter`。两种写法都吃：接口可能回带
  PEM 头尾，也可能回一整行裸 base64——**按行剔**（整行以 `-` 开头才丢），只剔 `-` 字符会把
  `BEGIN`/`END` 留在 base64 里，解出来是坏 DER。
- **Mojang 的章盖在哪**：`uuid16 + 到期毫秒8 + 公钥 DER`（大端，共 24 + DER 长度），章本身 256 字节。
  MSC 原样带上 wire，不重签也重签不了——重签等于伪造。
- **消息签名的载荷**（`ChatSigner.chatPayload`，10 段，大端）：
  `版本4(=1) | 发送者uuid16 | 会话uuid16 | 链上序号4 | salt8 | 时间戳8 | 正文长度4 | utf8 | 已阅条数4 | N×256`。
  `SignatureUpdater$Output` 本身就是 `java.security.Signature`，所以**没有**额外的前缀/加盐框。
- **两个最容易写错的坑，都由 jar 定**：
  1. **摘要里是秒，线上是毫秒**。`Instant.writeAsSeconds` 进载荷，`PacketBuffer.writeInstant`
     （8 字节毫秒）进帧。写反了服务端不报「格式错」，只报验签不过——界面上永远看不出为什么。
  2. **签名段是 `bool + 固定 256 字节`，没有长度前缀**（`MessageSignature` 的形状）；
     已阅清单在帧里是 `varint offset + 3 字节位图（20 位）+ 1 字节校验`，与它在摘要里那
     `varint 条数 + N×256` **不是一串字节**。
- **已阅跟踪没做**，发的是 offset=0 / 位图全 0 / 校验 0（服务端 `IGNORE_CHECKSUM = 0` 放过）。
  但它不是「以后补个写帧就行」：摘要里那 4 字节条数参与签名，改成真跟踪要连载荷一起改，
  老消息的签名对新载荷就不再成立——所以这一版**如实签空清单**，把条数写死在 0。
- **`chat_session_update` 帧**：`会话uuid16 | 到期毫秒8 | varint + X.509 DER | varint + 签章`。
  服务端拿 Mojang 的公钥验那枚签章，验不过直接踢：`multiplayer.disconnect.invalid_public_key_signature`、
  `expired_public_key`（钥匙过期后有 8 小时宽限）。
- **被拒的表现是系统消息，不是掉线**：`chat.disabled.missingProfileKey` / `chain_broken` /
  `invalid_signature` / `out_of_order_chat` 都走系统聊天通道。所以「连上了但话没送达」这个中间态
  只能在读数里看得出来——这正是下面那行读数的用途。
- **接线**：`RemoteConnection.attachChatKey` 分三条老实话（没凭据 / 凭据不是正版 / 取钥匙失败，
  失败原因带响应体摘要，但**不含 token**）；公告与聊天都从**泵线程**发出——同一条 AES/CFB8 流状态
  只能单写，`join()` 里发就等于插队。签名链的会话号是钥匙自带的那枚随机 UUID
  （原版 `LocalChatSession.create` 也是 `UUID.randomUUID()`），玩家 UUID 另算。
- **Drawer / authlib-injector 身份故意不取钥匙，这条是量出来的，不是「没实现」**：本机
  `authlib-injector-1.2.7.jar` 的 `ProfileKeyFilter.canHandle("api.minecraftservices.com")` +
  `handle(..., "/player/certificates", POST)` 直接回 `makeDummyResponse()` —— 现生成一把 RSA-2048、
  `expiresAt = now+48h`、`refreshedAfter = now+36h`，而 `publicKeySignature` 与
  `publicKeySignatureV2` **写死 `"AA=="`（1 字节）**；同时 `YggdrasilKeyTransformUnit` 把服务端的
  services 公钥换成 injector 自己那把。也就是说那枚章对任何公钥都验不出 256 字节的 SHA256withRSA，
  公告上去就是 `invalid_public_key_signature` 一句踢线 —— 比不公告（聊天退回无签名）更糟。
  `ProfileKey.fromPem` 坚持「签章必须 256 字节」正是拦这个，`ChatSignerTest` 里那条
  `rejectsAWrongLengthKeySignature` 注着同一份证据。
- **换钥匙 = 另起一条链**，这一条也是从字节码读出来的，不是推的：`ServerGamePacketListenerImpl
  .handleChatSessionUpdate` 验过签章调 `resetPlayerChatState(session)`，那里把
  `signedMessageDecoder` 整个换成 `session.createMessageDecoder(playerUUID)`；客户端侧
  `LocalChatSession.create(keyPair)` 给的是**新的** `UUID.randomUUID()` 会话号，
  `SignedMessageChain` 的构造把 `nextLink` 设成 `SignedMessageLink.root(...)`（序号 0）、
  `lastTimeStamp` 设回 `Instant.EPOCH`。所以 `PlaySession.rotateChatKey` 必须**新建 signer**，
  接着旧 signer 换钥匙 = 服务端从第一条起就 `chain_broken`。
- **新钥匙的到期时间不许倒退**：字节码是 `newData.expiresAt().isBefore(old.expiresAt())` →
  踢线（`ProfilePublicKey.EXPIRED_PROFILE_PUBLIC_KEY`）。`rotateChatKey` 对这种轮换直接返回 false，
  并且**一帧都不发**（发了就是自己找踢）。
- **服务端没有 services 公钥时不踢、只记一句**：`Ignoring chat session from {} due to missing
  Services public key` —— 没挂 authlib 的离线服走的就是这条，所以「公告了但没生效」在那种服上是常态，
  MSC 的读数只说「发出去了」，不说「服务端认了」。
- **轮换的取钥匙放在看门线程**（`RemoteConnection.watchChatKey`，30 秒看一眼
  `ProfileKey.dueRefresh()`）：取一次是一回阻塞的 HTTPS，压在泵线程上会把心跳与传送确认一起卡住；
  取回来只塞 `pendingChatKey`，换进会话与重新公告仍由泵线程做。失败退避 5 分钟——旧钥匙还在
  8 小时宽限期内，不必拿失败刷屏。不接这一步的话，挂得久的连接最后就是一句 `expired_public_key`。
- **读数**：遥测页新增一行「档案钥匙 - …」，报算法/公钥指纹/到期/公告次数/签名与无签名各发了几条/
  服务端回播到自己消息的最大链号——私钥与公钥正文都不出现，指纹是 DER 的 SHA-256 前 4 字节。
  上色按 `chatKeyAnnounced()` 这枚布尔走，不按中文文案匹配。
- **签名命令仍未做**：`chat_command_signed` 要 brigadier 解析树（`SignableCommand.of(ParseResults)` 的
  逐参数签名，且不带 `brigadier:` 前缀），不是「把命令串签一下」。现在发的命令走无签名那一条，
  强制签名的服上会被拒——照实摆着，不猜形状。
- 验证：`ChatSignerTest` 12 条（含一条用 node 独立算出的 74 字节 golden hex、一条真 RSA-2048 签完
  再按同一串字节验过、时间戳不回退、会话号 ≠ 玩家号、拒 RSA-1024）、`PlayWireTest` 加 3 条
  （签名帧只多 256 字节、长度不对整帧不写、公告帧逐字节 hex）、`OnlineLoginHandshakeTest` 加 1 条
  **端到端**：真加密压缩通道上公告 + 连发两条签名聊天，假服务端按协议解帧、拿公告里的公钥对
  重建载荷验签通过（密钥签章那环用档案钥匙顶一下——Mojang 的私钥 MSC 不可能有，这一环不在本地验）。
  端到端那一趟含轮换：**2 枚公告 + 3 帧聊天**，第三条的会话号跟着新钥匙走、链上序号回到 0；
  到期更早的那一次轮换断言「返回 false 且一帧都没多发」。
  `./gradlew test` = **235 条全绿**（原 219 + 本刀 16）。

## 原版注册表导表实测（2026-12-08，`tools/RegistryDump.java`，产物 `build-out/registry/*.json`）

物品这类数据**不能手写**：上线要写的是**注册序号**（`item_stack` 里那枚 varint），序号由服务端
注册表的注册顺序决定，手写清单既给不出号也给不出顺序；堆叠上限同理。这一刀把服务端 jar 真跑起来读。

### 怎么跑

`server/versions/1.21.11/paper-1.21.11.jar` 连同 `server/libraries` 的 **114 个依赖 jar**
一起塞进 `URLClassLoader`（parent 用 `getPlatformClassLoader()`，不与 MSC 自己的类混），
先 `SharedConstants.tryDetectVersion()`，再 `Bootstrap.bootStrap()`，然后反射
`BuiltInRegistries` 里所有 `Registry` 字段逐条倒表。命令行见「常用命令」。实测：
`bootStrap()` 单跑约 2 秒，**不起服务器、不占端口、不联网**（只读本机那份 jar）。

### 量到的条数

| 表 | 条数 | 落点 |
| --- | --- | --- |
| `item` | **1505** | 打进资源 `src/main/resources/msc/registry/item.json`（166KB），物品栏用它 |
| `block` | **1166** | 只在 `build-out/registry/block.json`，还没接（方块**状态**表是另一回事，见缺口盘点） |
| `entity_type` | **157** | 同上；`EntityTypeNames` 读的是盘上 tsv，还没人写过它 |

表头实测：`minecraft=1.21.11`、`protocol=774`、`dataVersion=4671`，另带 `dumpedAt`。
表头是**给加载方判生死用的**：协议号对不上，界面就摆这个数，不悄悄拿别的版本的表顶上来。

打进资源的是**导出来的数据**（标识符 + 数字），不是 jar 里的字节，也不含贴图 —— 与
「界面素材与字体」那一节的灰区说明是两回事；对外发布时若要撇清，重跑一次 `RegistryDump` 就能自采。

### 物品每条带四项，全部实测

- `id` —— 注册序号。抽查：`air=0`、`stone=1`、`granite=2`、`diamond=898`、`shulker_box=581`、
  `bucket=1012`、`water_bucket=1013`、`snowball=1016`。
- `maxStack` —— `Item#getDefaultMaxStackSize()`（1.20.5 起上限在这个方法上，不在 `ItemStack` 里）。
  分布 **1212 条 =64 / 244 条 =1 / 49 条 =16**；`bucket=16` 而 `water_bucket=1`，
  `snowball=16`、`potion=1`、`bow=1`、`shulker_box=1` —— 手写清单最容易写错的就是这一列。
- `itemClass` —— jar 里实现类的简单名，共 **70 种**：`BlockItem 909`、`Item 235`、
  `SpawnEggItem 87`、`DoubleHighBlockItem 28`、`StandingAndWallBlockItem 20`……
- `blockItem` —— `instanceof net.minecraft.world.item.BlockItem`，实测 **1025 条为真**。

### 四个坑（都是这一趟踩出来的）

- `Bootstrap.bootStrap()` **之前必须** `SharedConstants.tryDetectVersion()`，不然半路
  `IllegalStateException: Game version not set`。原版启动器就是先读 jar 根的 `version.json` 再 bootStrap。
- **1.21.11 把 `ResourceLocation` 改名成 `net.minecraft.resources.Identifier`**：
  `Registry#getKey(T)` 直接返回 `Identifier`，`keySet()` 返回 `Set<Identifier>`，
  `ResourceKey` 上是 `identifier()` 而不是 `location()`。名字要 `getNamespace() + ":" + getPath()`
  自己拼，**不能用 `toString()`** —— 它对 `minecraft` 命名空间会省掉前缀，导出来的表还得再补一遍。
- `SharedConstants.getVersion()` 在这个版本**不存在**，只有 `getCurrentVersion()`，
  返回 `net.minecraft.WorldVersion`，`name()` / `protocolVersion()` / `dataVersion()` 从它上面取。
- 实现类是包私有的：接口方法拿去 `invoke` 前必须 `setAccessible(true)`；接口上的 `default`
  方法也不在实现类的 `getDeclaredMethods()` 里，两边都得收。字段筛选要用
  `registryIface.isAssignableFrom(field.getType())`，不能拿 `getType().getName()` 等值比 `Registry` ——
  96 张里有 **10 张**声明成 `DefaultedRegistry`，而 `ITEM` / `BLOCK` / `ENTITY_TYPE` 恰好都在里面，
  等值匹配会把要导的三张一起漏掉。

### 创造分页的内容拿不到，就不落盘

`creative_mode_tab` 注册表在裸 `bootStrap()` 之后有 **14 个分页 key**，但每一页的
`getDisplayItems()` 都是**空集合** —— 分页内容是配方与标签重算（datapack reload）之后才填进去的。
导出器碰到「一条都解不出来」时**拒绝写文件并把原因打在 stdout**，不写半张假表。
所以物品栏的分页只能按注册表 id 顺序铺，页签筛选改用表里实测的 `blockItem` / `maxStack` / `itemClass`。

## 创造物品栏接真表 + 按 id 添物品（2026-12-08）

`ItemRegistry` 原来摆的是**手写的 45 条清单**（`CREATIVE_ITEMS`），堆叠上限按名字猜。这一刀换成导出来的表：

- 新增 `dev.msc.item.ItemTable`：读 classpath 的 `/msc/registry/item.json`，建 `byName` + `byId`
  两份索引（`byId` 是数组，越界与空洞都给 null）。**读不到表是一种状态**：`loaded()` 为假时
  `failure()` 原样给出原因，界面显示「没有表 + 原因」，`CREATIVE_ITEMS` / `CUSTOM` 一起删掉，
  不留任何回退清单。序号上挂了两条物品也判整张表不可信，而不是后写的顶掉前面的。
- 分页：4 行 × 9 列 = 36 格一屏，1505 条 = **42 页**，`<` / `>` 两枚 `GuiButton` 翻页；
  页码读数在右上角（`1/42`），搜索页那一格改报「命中数 / 表内总数」（`0/1505`）。
- 页签筛选全部走实测字段：`1` 只放 `blockItem`（1025 条）、`2` 只放 `maxStack==1`（244 条）、
  `3` 只放 `SpawnEggItem`（87 条）、`4` 放「非方块且可堆叠」（`!blockItem && maxStack>1`）、
  `5` 玩家背包、`6` 搜索。判据是表里的字段，不是物品名字里带的字。
- **按 id 匹配**：搜索页那一行 `GuiTextField`，回车走 `ItemTable.match(query, 1)`，命中就
  `PlayerInventory.addFirstFree(new ItemStack(name, maxStack))` —— 只占 0..35 的第一个空槽，
  护甲与副手留给玩家自己摆。提示条报「名字 / 序号 / 上限 / 落到第几槽」；
  没输入、没命中、背包满、没有表这四种情况各说一句实话，一个槽位都不动。
- 匹配次序：纯数字先当网络序号（`898` → `minecraft:diamond`）→ 完整名字（可省 `minecraft:` 前缀）
  → 路径前缀 → 路径包含；命中数封顶，界面拿不到一万行。文本没变就吃缓存，不重扫那 1505 条。
- 悬浮 tooltip 两行：第一行显示名，第二行是实测的 `#id 完整id x上限 实现类`；表里查不到的
  明说「表里没有」，不摆猜出来的号。
- 键盘路由：输入框聚焦时 1-9 是打字不是换快捷栏；`ESC` 永远关界面，`E` 只在输入框没聚焦时关。
  清焦点由 `GuiTextField.releaseFocusOutside` 在点击入口统一管，不靠每个界面各自记得。
- 顺手修掉一个真 bug：`dev.msc.protocol.Json` 在成员逗号之后没有 `skipSpace()`，
  所以**带缩进的 JSON 一律读不进**（报「第 25 个字符读不懂：这里该有 `"`）——
  导表产物正是缩进格式，这一条不修整张表都加载不了；`ItemTableTest` 一接上表就先炸在这一处，修完才全绿。
- 离屏自检：`-Dmsc.ui.screen=inventory` 出 `build-out/ui-inventory-0.png`（全部物品页，
  `1/42`、36 格、翻页箭头、快捷栏起手物），搜索页用 `-Dmsc.ui.click=403,101` 点第 7 页签出
  `build-out/ui-inventory-search.png`（标题「搜索」、读数 `0/1505`、输入框占满控制行、不与翻页箭头重叠）。
  本机没有官方安装，物品贴图缺，格子里只剩数量字 —— 版面照样核对。
- 验证：`./gradlew test` = **246 条全绿 / 31 个类**（原 235 + `ItemTableTest` 11 条）。

## 大类缺口盘点（2026-12-08，分母全部来自 jar 实测）

问的是「还差哪些基本类」。分母不从记忆里来，从 `server/versions/1.21.11/paper-1.21.11.jar` 数：

| 口径 | 服务端 1.21.11 实测 | MSC 现状 |
| --- | --- | --- |
| `Clientbound*Packet`（`network/protocol/game`） | **123 个** | `PlaySession` 认 **23** 个包名，其中 **19** 个有 `PlayWire` 的逐字段读法 |
| `Serverbound*Packet`（game） | **55 个** | `PlayWire` 有 **16** 个写法（心跳 / 传送确认 / pong / 聊天确认 / 批接收 / 命令 / 移动三型 / 玩家动作 / 有符号与无符号聊天 / 会话公告 / 客户端信息 / 自定义载荷） |
| `login` / `configuration` / `common` 方向 clientbound 包 | 5 / 5 / 13 | 登录与配置状态机走通（见 M2）：`login` 认 hello / login_finished / custom_query / cookie_request，`configuration` 认 keep_alive / pong / custom_payload(品牌) / select_known_packs / cookie / finish_configuration，其余「原样保留不回应」 |
| `BuiltInRegistries` 的静态注册表字段 | **96 张** | 导过 **3** 张，打进资源 **1** 张（`item`） |
| `Registries` 的动态（datapack）注册表 key | **144 个** | **0** |

### 缺的按「挡住什么」排，不按类名罗列

1. **`ItemStack` 的线上形状** —— 最挡路。`dev.msc.item.ItemStack` 现在只有 `(String id, int count)`，
   `PlayWire` 里**一个 `readItemStack` 都没有**（`grep -c readItemStack PlayWire.java` = 0）。1.20.5+ 的
   `item_stack` 是 `varint(count)` → `varint(itemId)` → 组件补丁（`varint` 增删计数 + 每个
   `DataComponentType` 的号与值），组件号表就在 `BuiltInRegistries.DATA_COMPONENT_TYPE`。
   不解这一条，`set_held_slot` / `container_set_content` / `set_slot` / `set_equipment`
   全都解不动，物品栏就只是本地自嗨。→ 任务 #16。
2. **区块（chunk）解码**。`ClientboundLevelChunkWithLightPacket` 与 `LightUpdate` 在服务端在，
   MSC 只认 `chunk_batch_finished` 那一句并回 `chunk_batch_received`；
   `PalettedContainer` / `LevelChunkSection` 的「位宽 + 调色板 + varint 长流」一个字节都没解
   （全仓 grep `PalettedContainer` = 0 命中）。现在的 `engine.WorldSnapshot` 走的是**进程内
   对象特权**那条路（直接读服务端活的 `LevelChunk`），不是协议 —— 远程服上拿不到。
   连带：**方块状态表**要的是 `Block.BLOCK_STATE_REGISTRY`，它是 `IdMapper<BlockState>`
   **而不是 `Registry`**，`RegistryDump` 现在的字段扫描扫不到它，要单开一条分支
   （`BlockStates` 的 javadoc 早就写了这一句）。
3. **容器 / 槽位协议类**。`OpenScreen` / `ContainerSetContent` / `SetSlot` / `ContainerClose`
   一个都没解，`BuiltInRegistries.MENU`（`MenuType`）没导。「点开箱子看见里面的东西」
   这一整件事目前**没有对应的类**。
4. **方块实体（BlockEntity）**。`BuiltInRegistries.BLOCK_ENTITY_TYPE` 没导，
   区块包尾部的 `block_entities` NBT 列表没解。 chests / 熔炉一类在客户端就是空的。
5. **动态注册表（144 张 key）**：`Registries.BIOME` / `DIMENSION_TYPE` / `DIMENSION` /
   `LEVEL_STEM` 等。`login` 包已解出维度名字，但 `respawn` 只报「剩余字节多少、本轮不读字段」；
   生物群系与维度类型 id 现在只是数字。线上路径是配置阶段的 `registry_data`
   （`net/minecraft/core/RegistrySynchronization`），但 1.20.5+ 服务端**不再**把 `minecraft:block`
   发给客户端 —— 所以静态表只能自采，这一刀的 `RegistryDump` 就是那条路。
6. **标签（tag）**。`TagQuery` 包与 `net/minecraft/tags/TagLoader` 一类没有。没有标签，
   「这格算不算一堵墙」「这根是不是原木」只能靠方块名硬猜。
7. **玩家信息与状态**：`PlayerInfoUpdate`（列表、延迟、皮肤）、`SetPlayerTeam`、`SetHealth`、
   `SetExperience`、`SetHeldSlot` 都没解；`PlayerAbilities` 只解了 `can_fly` 那一位。
8. **世界事件与音效**：`Explode`、`LevelEvent`、`LevelParticles`、`Sound`、`SoundEntity`、
   `StopSound`。MSC 有 `dev.msc.sound`（ogg / vorbis 解码底子），但没接上协议。
9. **实体数据剩下的洞**：`EntityDataSerializers` 已表驱动，序列化器 18（`VILLAGER_DATA`）
   宽度还没量 → 任务 #18；`add_entity` 的类型号还是本地数字，`entity_type.json` 已导但
   `EntityTypeNames` 的盘上表（`~/.msc/protocol/entity-types-<protocol>.tsv`）还没人写过 → 任务 #15。
10. **配方 / 合成**：`UpdateRecipes`、`RecipeBookAdd/Remove`、`PlaceGhostRecipe`；
    生存玩法才需要，排在上面那些之后。

### 已确认存在、这一趟记下来的类路径（免得下次再翻 jar）

`net/minecraft/core/RegistrySynchronization`、`net/minecraft/resources/RegistryDataLoader`、
`net/minecraft/network/RegistryFriendlyByteBuf`、`net/minecraft/network/codec/StreamCodec`、
`net/minecraft/core/component/{DataComponents,DataComponentType,DataComponentMap,PatchedDataComponentMap}`、
`net/minecraft/world/item/component/CustomData`、
`net/minecraft/world/level/chunk/{PalettedContainer,LevelChunkSection}`、
`net/minecraft/world/inventory/MenuType`、`net/minecraft/tags/TagLoader`、
`net/minecraft/server/packs/repository/PackRepository`、`net/minecraft/world/level/LevelReader`、
`net/minecraft/world/entity/{Entity,LivingEntity,player/Player}`。
**命名注意**（1.21.11 实测）：没有 `ResourceLocation`（叫 `resources/Identifier`）、
没有 `world/level/chunk/ChunkSection`（叫 `LevelChunkSection`）、没有 `network/protocol/CodecHelper`、
没有 `tags/TagManager`、没有 `CoreRegistries`；`ClientIntentionPacket` 在 `network/protocol/handshake/` 下。

## 记下来的未来项

- **可更改热键绑定**：仿原版「控制」页，键位能改、能落盘；现在 `KeysSettingsScreen` 只是只读清单。
- **可切换的悬浮游戏画面窗口**：世界画面能脱离主窗口单独悬浮，用来边看服务端控制台边看世界。
- **下一刀的顺序按「大类缺口盘点」那一节走**：`ItemStack` 线上形状（组件补丁 +
  `DATA_COMPONENT_TYPE` 表）→ 容器/槽位包 → 区块调色板 → 方块实体 → 动态注册表与标签。
  物品栏现在能按 id 添东西，但那份 `ItemStack` 还是本地形状，**没上线过**。
- **创造分页的真实内容**：要配方/标签重算之后才有，裸 `bootStrap()` 拿不到；
  现在页签筛选是实测字段的近似，不是原版那一套分页。

## 正版登录（规划，1 与 3 并行）

- **1 正路**：Microsoft 设备码 → Xbox Live（XBL/XSTS）→ `api.minecraftservices.com` 拿 profile/access token → 协议加密握手（服务端 RSA 公钥加密共享密钥，AES/CFB8）→ `sessionserver.mojang.com/session/minecraft/join` → 在线服。需要新增 `dev.msc.auth` 与 `PacketChannel` 的加密切换；聊天签名（`enforce-secure-profile`）另算 —— **已算过**（profile key + 消息签名，见「档案钥匙与消息签名实测」一节）。
- **3 本机豁免（调试后门）**：ASM agent 在 `ServerLoginPacketListenerImpl` 的 hello 分支上，对 `127.0.0.1/::1` 且 `-Dmsc.online.bypassLoopback=true` 时跳过加密与会话校验，直接按离线 profile 完成登录。默认关、只认 loopback、日志大声；它不替代 1，只是让「本机在线服」能调试。
- 未做：签名命令（要 brigadier 解析树）、已阅清单跟踪、皮肤上传/披风、token 刷新之外的账号管理。

## 里程碑

1. `dev.msc.server`：Paper 构建获取（fill API）→ 内嵌宿主 → 生命周期与日志转发（**已完成**，见上节实测）
2. `dev.msc.protocol`：VarInt / PacketBuffer / handshake+status → 探针玩家进服 → play 心跳/认传送/
   聊天/执行命令（**已完成**，见「play 状态」一节；命令要能用得先把焦点玩家写进 `ops.json`）。
   未做：区块与实体解析、加密；**移动与视角包已完成**（见「走动、临时提权与 ops.json」一节）；
   聊天签名排在万用客户端 M2 之后。
3. `dev.msc.bridge`：焦点客户端接进生产路径 —— **协议通道已完成**（自动加入 → 进 play → 代玩家发命令与
   聊天，见「焦点客户端接入实测」）。未做：`ServerPlayer` **对象特权通道**（不经 socket 在进程里造玩家）、
   移动包
4. `dev.msc.engine`：LWJGL 窗口与 GL 主界面，接「服务器运行」入口 —— **主界面已完成**（在 `dev.msc.ui`），
   「加入服务端」的实际开服动作接在里程碑 1/2/3 的宿主、协议层与焦点客户端上；方块与实体渲染未开工
5. 官方客户端闭环：自动加入本机 Paper，作为插件行为的可视验证台

`server/` 已被 `.gitignore` 排除（内含 Mojang 版权制品，不要提交）。
