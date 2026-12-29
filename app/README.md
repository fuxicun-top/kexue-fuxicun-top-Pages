# 小周节点测速（安卓 APP）

内嵌 Xray 核心的节点下载测速 APP：导入订阅后选哪个节点就用哪个节点连接测速，
不用开 v2rayNG、不开 VPN 权限、不影响其他应用。

- 包名：`top.fuxicun.xiaozhou.speedtest`
- 核心：2dust/AndroidLibXrayLite `v26.12.22`（Xray-core v26.12.22，v2rayNG 同款），
  CI 构建时从官方 Releases 下载并校验 SHA-256，不提交进仓库
- 架构：arm64-v8a，Android 7.0（API 24）+
- 界面固定简体中文

## 功能

- 订阅导入：订阅链接（多订阅、手动刷新）、粘贴多行链接、base64 订阅、
  Clash YAML、sing-box JSON；解析 vless/trojan/ss/vmess/wireguard(Warp)/socks/http
- 节点列表：名称、address:端口、协议·传输·SNI，搜索/筛选/排序/多选
- 测速：单节点、批量（选中/筛选）逐个自动连测排名；Cloudflare / 东京 LibreSpeed /
  自定义源；时长/连接数/流量上限可调；实时速度、1 秒滑动窗口最大、平均、
  稳定平均（剔除前 2 秒）、速度曲线、延迟（预热后多次取最小/中位）、出口 IP/机房
- 变量开关：TLS 分片（自动按订阅 fragment 参数 / 开 / 关，面板
  `fragment=1,40-60,30-50,tlshello` 翻译为 Xray finalmask）、ECH（按订阅/强制关）、
  批量分片开/关各测一轮对比
- 历史：按节点筛选、按 address 对比汇总、删除/清空、一键复制中文结果
- APP 内更新：检查 GitHub Releases `app-vX.Y.Z`，下载 APK 调起系统安装

## 构建与发布

push 到 `app` 分支（`app/**` 路径）触发 `.github/workflows/app-release.yml`：
下载 AAR → 单元测试 → 构建签名 Release APK → 发布 GitHub Release（tag `app-v<versionName>`）。
版本号在 `app/app/build.gradle` 的 `appVersionName/appVersionCode`，发新版时同步 bump。

### 签名 secret（保证覆盖更新）

在仓库 Settings → Secrets and variables → Actions 配置：

- `APP_KEYSTORE_BASE64`：PKCS12 keystore 文件的 base64
- `APP_KEYSTORE_PASSWORD`：keystore 密码
- `APP_KEY_ALIAS`：`xiaozhou`
- `APP_KEY_PASSWORD`：key 密码（与 keystore 相同可省略）

未配置时 CI 用一次性临时签名，APK 可安装但下个版本无法覆盖更新（需卸载重装）。
私钥绝不能提交进本公开仓库。

## 说明

- 节点凭据（UUID/密码/私钥）只存 APP 私有存储，不显示明文、不进日志
- 出口 IP 是流量出节点后的地址，不等于 address 入口 IP
- Telegram MTProto 代理只能通 Telegram 流量，测不了下载速度，不在支持范围
