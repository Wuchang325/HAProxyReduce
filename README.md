<div align="center">

# HAProxyReduce

**简体中文**

**一款让 Velocity 与 Paper/Folia 服务端正确识别 HAProxy 代理协议、获取玩家真实 IP 的插件，自动区分代理连接与直连。**

*Identify HAProxy PROXY protocol connections on Velocity and Paper/Folia, so your server always sees the player's real IP.*

[![Release](https://img.shields.io/github/v/release/Wuchang325/HAProxyReduce?style=flat-square&label=Release&color=40c9c0)](https://github.com/Wuchang325/HAProxyReduce/releases)
[![Stars](https://img.shields.io/github/stars/Wuchang325/HAProxyReduce?style=flat-square&label=Stars&color=f0b429)](https://github.com/Wuchang325/HAProxyReduce/stargazers)
[![License](https://img.shields.io/badge/License-LGPL--3.0-3fb950?style=flat-square)](./LICENSE)
[![Platform](https://img.shields.io/badge/%E5%B9%B3%E5%8F%B0-Velocity%20%7C%20Paper%20%7C%20Folia-64748b?style=flat-square)](https://github.com/Wuchang325/HAProxyReduce/releases)

<br>

[![下载](https://img.shields.io/badge/%E4%B8%8B%E8%BD%BD-GitHub%20Releases-3b82c4?style=for-the-badge)](https://github.com/Wuchang325/HAProxyReduce/releases)
[![问题反馈](https://img.shields.io/badge/%E5%8F%8D%E9%A6%88-GitHub%20Issues-8b949e?style=for-the-badge)](https://github.com/Wuchang325/HAProxyReduce/issues)

</div>

---

## 介绍

**HAProxyReduce** 处理 HAProxy 代理协议与直连连接的自动识别，让 Velocity 和 Paper/Folia 服务端都能获取玩家真实 IP。内置白名单 / 黑名单访问控制与配置热重载，也提供对外 API 供其他插件集成。

---

## 功能特性

- **自动识别**：通过 PacketEvents 在连接最早期注入检测器，自动区分代理连接与普通直连，服务端无需开启任何代理协议选项。
- **访问控制**：白名单 / 黑名单四种模式，支持 IPv4、IPv6、CIDR 与域名，可按需信任上游代理。
- **配置热重载**：修改配置后自动生效，无需重启服务端。
- **外部名单文件**：名单可引用独立文件，方便外部程序（如自动化面板）更新代理列表。
- **对外 API**：提供连接查询与配置修改接口，方便其他插件集成。
- **连接日志**：记录代理连接的真实来源，支持调试模式输出详细信息。

---

## 快速开始

1. 从 [Releases](https://github.com/Wuchang325/HAProxyReduce/releases) 下载对应平台的 JAR，与 [PacketEvents](https://github.com/retrooper/packetevents/releases) 2.15.0+（注意选择与平台匹配的版本）一起放入 `plugins/` 目录。
2. 重启服务端，插件会在 `plugins/HAProxyReduce/` 生成默认配置。
3. 按需修改 `config.yml` 中的白名单模式与名单，保存后自动重载。

> 详细的配置说明与常见用法见下方「配置」章节。

---

## 工作原理

HAProxyReduce 通过 PacketEvents 公开的 `UserConnectEvent` 在连接建立最早期注入 Netty 检测器，自行识别并解析 PROXY v1/v2 头，剥离后把真实客户端地址交给服务端：

- **Paper / Folia**：不需要 `config/paper-global.yml` 中的 `proxy-protocol: true`，保持关闭即可
- **Velocity**：不需要 `velocity.toml` 中的 `haproxy-protocol = true`，保持关闭即可


---

## 配置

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

---

## 兼容性

- **PacketEvents**：2.15.0+
- **Paper / Folia**：1.20.1+
- **Velocity**：3.3+
- **JDK**：21+

不支持 Spigot、CraftBukkit 等服务端。升级服务端后仍建议验证一次真实连接。

---

## 参与贡献

欢迎反馈问题与提交 PR。提交 Issue 时建议附上：

- 服务端平台与版本
- 插件版本
- 完整错误日志与配置文件内容
- 重现步骤

### 从源码构建

项目分为 `common`（配置、规则、协议探测和 API）、`velocity` 与 `paper`（平台接入）三个模块，需要 JDK 21：

```bash
git clone https://github.com/Wuchang325/HAProxyReduce.git
cd HAProxyReduce
./gradlew build          # Windows 使用 gradlew.bat
```

可安装产物为 `paper/build/libs/HAProxyReduce-Paper-*.jar` 和 `velocity/build/libs/HAProxyReduce-Velocity-*.jar`。快照构建追加 `-PreleaseBuild=false -PversionSuffix=-SNAPSHOT`。

公共模块包含 CIDR、白名单模式、配置重载及 Netty 连接处理的回归测试。CI 在 `main`、`master` 的推送和 PR 时执行构建，同时运行 Velocity 4.x 兼容性验证轨（JDK 25 编译 velocity-api 4.3.1）；推送 `v*` 标签时自动创建 GitHub Release。

## 统计

Paper / Folia 平台：
![bStats Bukkit](https://bstats.org/signatures/bukkit/HAProxyReduce.svg)

Velocity 平台：
![bStats Velocity](https://bstats.org/signatures/velocity/HAProxyReduce.svg)

---

## 许可证

本项目基于 [GNU Lesser General Public License v3.0](./LICENSE) 开源。运行时依赖的 [PacketEvents](https://github.com/retrooper/packetevents)（GPL-3.0）作为独立插件由用户自行安装，不随本插件分发。

<div align="center">

**HAProxyReduce** · Wuchang325

Copyright © 2026 Wuchang325

</div>
