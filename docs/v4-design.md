# HAProxyReduce v4.0.0 迁移设计（PacketEvents 过渡）

> 状态：已定型（2026-12-12），依据三平台 spike 实测。spike 产物与结果文件留存于 D:\Projects\pe-spike\。

## 目标与动机

消除对 ProtocolLib 的运行时依赖与 `ChannelActivationInterceptor` 反射替换 hack，改用 PacketEvents（PE）2.15.0 公开的 `UserConnectEvent` 作为 pre-data 注入点。PE 官方支持 Paper/Folia（spigot 模块）与 Velocity 3.x/4.x（velocity 模块），注入时机经三平台实测在任何数据到达之前，等价且稳定。

## 核心架构决策

### 1. PE 为运行时插件依赖，不打包

- HAProxyReduce 保持 LGPL-3.0；PE（GPLv3）作为独立插件由用户安装，不进入我们的发布 jar，规避许可组合问题。
- Paper 端 `plugin.yml` 声明 `depend: [packetevents]`，保证加载顺序：PE onLoad → PE onEnable → 我们 onEnable。spike 中观察到的 `IllegalPluginAccessException`（InternalGlobalBukkitListener 注册被拒）由乱序引起；depend 保证我们注册 listener 时 PE 已 enabled，不再触发。
- Velocity 端 `velocity-plugin.json` 声明 required 依赖 `packetevents`。
- PE 版本钉 2.15.0（compileOnly）。

### 2. 注入点：PE UserConnectEvent（HIGHEST 优先级）

```kotlin
PacketEvents.getAPI().eventManager.registerListener(
    object : PacketListenerAbstract(PacketListenerPriority.HIGHEST) {
        override fun onUserConnect(event: UserConnectEvent) {
            val ch = event.user.channel as Channel
            ch.pipeline().addFirst("haproxy-detector", createDetector())
        }
    }
)
```

三平台实测结论（spike）：
- UserConnectEvent 在 channel init 期、任何数据到达前触发；
- addFirst 拿到 index 0，PROXY 头 + MC 首包先于一切 handler 到达 detector；
- Folia 上 PE 注入在 netty 层，不受区域化线程模型影响（folia-supported 实测通过）。

Paper 端不再需要 ProtocolLib、`ChannelActivationInterceptor`、`PaperMain.inject()` 的反射链，全部移除。Velocity 端移除 `DetectorInitializer` 的 ChannelInitializer 包装与 `proxy-protocol` 强制检查（PE 不要求服务端启用 haproxy-protocol；插件自身承担检测）。

### 3. 解析器：内联解析，移除 HAProxyMessageDecoder 依赖

spike 实测证实 netty `addAfter` 产物只向后传播、不上行——detector 在 index 0 无法收到下游 decoder 产出的 `HAProxyMessage`。v4.0.0 改为内联解析：

- common 新增 `ProxyHeaderParser`：解析 PROXY v1（ASCII 文本行）与 v2（二进制），产出 `ParsedProxyHeader(version, command, sourceAddress, sourcePort, destAddress, destPort)`；
- `HAProxyDetector`（ByteToMessageDecoder）保留前缀匹配、分片等待、僵死连接关闭逻辑；decode 命中后直接 `skipBytes(headerLen)` 剥头，后续字节原样透传；
- 连接日志（Paper/Velocity 的 HAProxyConnectionLogger）改用 `ParsedProxyHeader`，不再监听 netty `HAProxyMessage`；logger 改挂 detector 内部回调（解析成功时同步记录），去掉 pipeline 上的独立 handler。

### 4. 语义保持（v3 兼容面）

- 白名单四种模式、黑名单优先、SOFT_FALLBACK 降级、非信任来源断连：逻辑不变（ProxyAccessControl 不动）；
- 剥离后首个 MC 包不再被 HAProxy 头污染——v3 用 HAProxyMessageDecoder 时「头+尾包」在同一 decode 周期重組；v4 内联 skipBytes 等价达成，测试用例逐条迁移；
- API（HAProxyReduceAPI）、配置键、命令、热重载、ConnectionTracker 全部不变；
- Paper `plugin.yml` 从 paper-plugin.yml 形态改为 legacy plugin.yml 形态（PE depend 语义 + 探针验证过 legacy 在 Paper 26.4 正常加载）。`api-version`、`folia-supported`、命令注册（CommandMap）与权限保持。

### 5. 已知风险与边界

- PE init bug（InternalGlobalBukkitAdapter）只在 PE 自身作为插件正常启用时不会发生；我们的代码不调用 `PacketEvents.init()`，仅复用其 API；
- status ping / 无 PROXY 头直连：detector 前缀不匹配即自移除，零干扰（回归测试覆盖）；
- PROXY v1/v2 全格式由单测覆盖（v3 测试基线迁移 + v2 二进制分支新增）；
- Velocity 3.x 运行时兼容由 CI velocity4 矩阵 + 发布构建双轨验证（PE velocity 模块字节码 Java 8，反射面在 3.x/4.x 稳定存在）。

## 版本矩阵

- PE：2.15.0（spigot / velocity 双 artifact）
- Paper：1.20.1+（compileOnly 1.20.1，运行时实测 26.4）；Folia 1.21.11 实测通过
- Velocity：3.3.0-SNAPSHOT API 编译（release），4.3.1 验证矩阵（CI velocity4 轨）
- JDK：21 工具链发布，JDK 25 验证轨
- Kotlin：2.2.0（release）/ 2.3.0（验证轨）
