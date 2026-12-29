# 启用 APP 打包 CI（一次性操作）

Muse 的 GitHub 连接器没有 workflows 写权限（推 `.github/workflows/` 返回 403），
所以 workflow 文件需要仓库管理员在 GitHub 网页端手动创建一次。之后每次 push
到 `app` 分支都会自动打包发布，不用再手动。

## 第一步：创建 workflow 文件

1. 打开仓库，切换到 `app` 分支
2. Add file → Create new file，文件名填 `.github/workflows/app-release.yml`
3. 内容复制本目录 `app-release.workflow.yml` 的全文
4. Commit 到 `app` 分支（不要提交到 main）

## 第二步：配置签名 secret（保证 APP 能覆盖更新）

仓库 Settings → Secrets and variables → Actions → New repository secret，添加：

- `APP_KEYSTORE_BASE64`：keystore 文件的 base64 全文
- `APP_KEYSTORE_PASSWORD`：keystore 密码
- `APP_KEY_ALIAS`：`xiaozhou`
- `APP_KEY_PASSWORD`：与 keystore 密码相同

keystore 已生成在主号工作区 `xiaozhou-speedtest-signing/`（不在仓库里），
base64 与密码分别在 `keystore-base64.txt`、`keystore-password.txt`。
私钥不要提交进仓库、不要发到公开渠道。

不配 secret 也能构建，但每次签名不同，APP 无法覆盖更新，只能卸载重装。

## 第三步：触发构建

创建 workflow 文件后，push 任意 `app/**` 改动到 `app` 分支，
或在 Actions 页手动 Run workflow。构建成功后自动发布
GitHub Release（tag `app-v<版本号>`，附 APK），APP 内更新即从这里拉取。
构建失败会自动开 Issue 附日志尾部。
