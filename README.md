<div align="center">
  <h1>HAProxyReduce</h1>
  <p>一款 Minecraft 服务器插件，为 Velocity 与 Paper/Folia 提供 HAProxy 代理协议支持。</p>

  <a href="https://github.com/Wuchang325/HAProxyReduce/blob/main/LICENSE"><img src="https://img.shields.io/badge/license-LGPL3.0-green" alt="license"></a>
  <a href="https://github.com/Wuchang325/HAProxyReduce/releases"><img src="https://img.shields.io/github/v/release/Wuchang325/HAProxyReduce" alt="release"></a>
  <a href="#"><img src="https://img.shields.io/badge/Velocity-3.3--4.x-blue" alt="Velocity 3.3-4.x"></a>
  <a href="#"><img src="https://img.shields.io/badge/Paper-1.20.1-green" alt="Paper 1.20.1"></a>
  <a href="#"><img src="https://img.shields.io/badge/Folia-1.20.1-purple" alt="Folia 1.20.1"></a>
  <a href="#"><img src="https://img.shields.io/badge/JDK-21-orange" alt="JDK 21"></a>
  <a href="#"><img src="https://img.shields.io/badge/Kotlin-2.2.0-red" alt="Kotlin 2.2.0"></a>
  <a href="#"><img src="https://img.shields.io/badge/bStats-3.0.2-blue" alt="bStats-3.0.2"></a>
</div>

## 简介

HAProxyReduce 处理 HAProxy 代理协议与直连连接的自动识别，让 Velocity 和 Paper/Folia 服务端都能正常获取真实客户端 IP。内置访问控制与配置热重载，也提供对外 API 供其他插件集成。

## 核心功能

- 支持 Velocity 与 Paper/Folia 双平台
- 自动识别 HAProxy 代理连接与直连
- 白名单 / 黑名单访问控制
- 配置热重载，改完即生效
- 对外 API，方便其他插件调用
- 连接日志记录与调试模式
- 底层基于 Netty，协议处理开销低

## 安装

1. 从 [Releases](https://github.com/Wuchang325/HAProxyReduce/releases) 下载对应平台的 JAR。
2. 安装 [PacketEvents](https://github.com/retrooper/packetevents) 2.15.0+（对应平台版本）到 `plugins/` 目录。
3. 重启服务端。

### 平台依赖

- **Paper / Folia**：必须安装 PacketEvents 2.15.0+（Spigot 版插件）
- **Velocity**：必须安装 PacketEvents 2.15.0+（Velocity 版插件）

### 启用代理协议

无需在服务端开启任何代理协议选项。HAProxyReduce 通过 PacketEvents 在连接建立最早期注入检测器，自行识别并解析 PROXY v1/v2 头：

- **Paper / Folia**：不需要 `config/paper-global.yml` 中的 `proxy-protocol: true`，保持关闭即可
- **Velocity**：不需要 `velocity.toml` 中的 `haproxy-protocol = true`，保持关闭即可

## 配置

首次启动后，在 `plugins/HAProxyReduce/` 生成 `config.yml`。

### 示例

```yaml
whitelist:
  mode: EMPTY_DENY_ALL
  ips:
    - "127.0.0.1"
    - "192.168.1.0/24"
    - "::1"

blacklist:
  enabled: false
  ips: []

connection-tracker:
  # 待处理连接超时（秒）
  timeout: 30
  # 清理间隔（分钟）
  cleanup-interval: 5

hot-reload:
  enabled: true
  check-interval: 30

logging:
  debug: false
  warn-once: true
```

### 白名单模式

| 模式 | 行为 |
|------|------|
| `DISABLED` | 关闭白名单，只做 HAProxy 协议检测 |
| `EMPTY_ALLOW_ALL` | 白名单为空时放行所有；非空时仅放行列表内 IP |
| `EMPTY_DENY_ALL` | 白名单为空时拒绝所有；非空时仅放行列表内 IP |
| `SOFT_FALLBACK` | 与 `EMPTY_DENY_ALL` 相同，但名单外来源发送 PROXY 头时不断连，降级为普通直连处理 |

这里的“放行”表示信任来源代理发送的 PROXY 头。普通 Minecraft 直连不受黑白名单限制；非信任来源发送 PROXY 头时会关闭连接（`SOFT_FALLBACK` 模式下降级为直连）。

支持 IPv4、IPv6、CIDR 和域名（域名在启动或重载时解析一次，其解析到的全部地址都会进入名单）。旧版 camelCase 配置键（如 `connectionTracker`、`hotReload`、`warnOnce`）继续兼容，API 保存配置时统一使用上面的 kebab-case 键。同一选项不能同时设置两种拼写。

### 外部名单文件

`whitelist.files` 可引用外部名单文件（相对 `config.yml` 所在目录），每行一条 IP/CIDR/域名，`#` 后为注释，行内注释同样支持：

```yaml
whitelist:
  mode: EMPTY_ALLOW_ALL
  files:
    - "proxies.txt"
  ips:
    - "127.0.0.0/8"
```

加载与热重载时，文件内的条目会合并进白名单（不回写 `config.yml`）。文件缺失或读取失败按无效配置处理：热重载会保留上一次有效配置，并在日志说明原因。外部程序可独立更新名单文件，插件按热重载间隔自动生效。

### 黑名单

- 启用后，拒绝黑名单来源发送的 PROXY 头，普通直连仍可使用（`SOFT_FALLBACK` 模式下黑名单同样直接断连，优先级高于软降级）
- 黑名单优先级高于白名单

### 热重载

开启后按 `check-interval`（秒）检查配置变更，无需重启。手动重载、自动重载与 API 修改共用同一份配置和访问规则。

修改热重载开关或间隔后，重载会重新设置检查任务；已关闭热重载时需执行 `/haproxyreload` 才能重新启用。Velocity 连接清理使用最新超时设置，新的清理间隔从下一次任务调度起生效。

无效模式、规则、字段类型或非正间隔会导致重载失败，日志会说明原因，并保留上一次有效配置。API 修改名单时会验证规则并原子写入配置文件。

## 命令

Paper / Folia 默认授予 OP 权限；Velocity 通过权限系统授予以下节点，控制台默认可执行。

| 命令 | 权限节点 | 说明 |
|------|----------|------|
| `/haproxyreload` | `haproxyreduce.reload` | 手动重载配置 |
| `/haproxystatus` | `haproxyreduce.status` | 查看当前配置与名单数量 |

## 兼容性

- **JDK**：21+
- **PacketEvents**：2.15.0+
- **Paper / Folia**：1.20.1+（三平台实测覆盖 Paper 26.4 / Folia 1.21.11）
- **Velocity**：发布构建使用 3.3.0-SNAPSHOT API，快照构建使用 3.5.0-SNAPSHOT API（4.x 实测覆盖 Velocity 4.1.1）；CI 另有 Velocity 4.x 验证轨

不支持 Spigot、CraftBukkit 等服务端。

注入通过 PacketEvents 公开事件 API（UserConnectEvent）完成，不依赖 ProtocolLib 或 Velocity 内部结构；升级服务端后仍应验证真实连接。

## 开发与构建

项目分为 `common`（配置、规则、协议探测和 API）、`velocity` 与 `paper`（平台接入）三个模块。需要 JDK 21，使用仓库中的 Gradle Wrapper：

```powershell
# 编译、测试并打包两个平台
.\gradlew.bat build

# 快照构建：切换 Velocity API 并给产物版本添加后缀
.\gradlew.bat build -PreleaseBuild=false -PversionSuffix=-SNAPSHOT
```

Linux / macOS 使用 `./gradlew`。可安装产物为 `paper/build/libs/HAProxyReduce-Paper-*.jar` 和 `velocity/build/libs/HAProxyReduce-Velocity-*.jar`。

公共模块包含 CIDR、白名单模式、配置重载及 Netty 连接处理的回归测试。CI 在 `main`、`master` 的推送和 PR 时执行构建，也支持手动选择 release / snapshot；CI 同时运行 Velocity 4.x 兼容性验证轨（JDK 25 编译 velocity-api 4.3.1），推送 `v*` 标签时自动创建 GitHub Release。

## 问题反馈

提交 Issue 时建议附上：

- 服务端平台与版本
- 插件版本
- 完整错误日志
- 配置文件内容
- 重现步骤

## bStats 统计

Paper / Folia 平台：
![bStats Bukkit](https://bstats.org/signatures/bukkit/HAProxyReduce.svg)

Velocity 平台：
![bStats Velocity](https://bstats.org/signatures/velocity/HAProxyReduce.svg)

## 星星

[![Stargazers over time](https://starchart.cc/Wuchang325/HAProxyReduce.svg?variant=adaptive)](https://starchart.cc/Wuchang325/HAProxyReduce)
