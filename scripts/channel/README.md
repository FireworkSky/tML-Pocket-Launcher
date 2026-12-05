# tML Pocket Launcher 腾讯频道助手

助手每两分钟检查「tMLPocketLauncher启动器」频道的新帖，首次运行从当前时间开始。它将帖子标题和正文的前 3000 个字符交给配置的模型。常见问题使用固定答复。其他启动器问题会检索服务器上的源码索引，将最多五段相关代码或文档交给模型，核对引文后附上具体提交和行号。资料不足时跳过。

## 在 Linux 上托管

需要 Python 3、systemd 和一份可调用的 [ds-free-api](https://github.com/NIyueeE/ds-free-api) 实例。下列命令在仓库根目录以 root 运行。将腾讯 CLI 安装到服务用户可访问的系统路径。

```sh
npm install --global --prefix /usr/local tencent-channel-cli@1.0.10
id tml-channel >/dev/null 2>&1 || useradd --system --create-home --home-dir /var/lib/tml-channel --shell /usr/sbin/nologin tml-channel
install -d -m 0700 -o tml-channel -g "$(id -gn tml-channel)" /var/lib/tml-channel
install -d /opt/tml-channel
install -m 0644 scripts/channel/assistant.py scripts/channel/source_knowledge.py scripts/channel/mod_report.py /opt/tml-channel/
install -m 0644 scripts/channel/tml-channel.service /etc/systemd/system/
sudo -Hu tml-channel /usr/local/bin/tencent-channel-cli login --json
# 使用在目标频道拥有评论权限的 QQ 扫码，完成授权后执行
sudo -Hu tml-channel /usr/local/bin/tencent-channel-cli login poll-token --json
```

用 `sudoedit /etc/tml-channel.env` 填写模型接口配置。该地址需要从服务器可访问，默认值指向同机的 ds-free-api。模型名应与实例的 `/v1/models` 一致。

源码问答使用 Git 提交快照。在有仓库的机器上运行 `python scripts/channel/source_knowledge.py export <新的快照目录>`。将目录复制到服务器后运行 `python3 /opt/tml-channel/source_knowledge.py index <快照目录>`，并将环境配置中的 `TML_SOURCE_INDEX` 指向该目录里的 `source.sqlite3`。默认路径为 `/opt/tml-channel/source/source.sqlite3`。更新版本时重新导出、建索引并切换目录。索引需要 Python 自带的 SQLite 支持 FTS5。

```ini
DS_BASE_URL=http://127.0.0.1:22217/v1
DS_API_KEY=替换成该实例签发的密钥
DS_MODEL=deepseek-default
TENCENT_CHANNEL_CLI=/usr/local/bin/tencent-channel-cli
```

```sh
chmod 0600 /etc/tml-channel.env
systemctl daemon-reload
systemctl enable --now tml-channel
systemctl status tml-channel
journalctl -u tml-channel -n 30 --no-pager
```

密钥暂缺时可将 `DS_API_KEY=` 留空，服务先巡检并保存新帖编号。补齐模型配置后运行 `systemctl restart tml-channel`，服务会从队列中处理待答帖子。

用 `systemctl stop tml-channel` 暂停托管，`systemctl start tml-channel` 恢复。SQLite 状态保存在 `/var/lib/tml-channel/channel.sqlite3`，重启后接着处理。发送期间连接中断时记录保留为 `sending`，请在频道核对对应帖子。可用下面的命令查看待核对的帖子。

```sh
sqlite3 -readonly /var/lib/tml-channel/channel.sqlite3 "SELECT id, datetime(created,'unixepoch') AS created_utc FROM posts WHERE state='sending';"
```

## 模组故障帖

在频道发新帖，提供工坊链接或内部模组名、模组版本、tModLoader 版本和日志里的异常栈。例如 `工坊 ID 2562953970 闪退，模组版本 5.3.0，tML 2026.09.3.1，at BetterZoom.CameraSystem.ModifyTransformMatrix(...)`。

助手匿名下载 tModLoader 工坊应用 1281930 的条目，从包头选择版本，校验载荷后提取主程序集，用 ILSpy 读取匹配的唯一方法。结果记录所用包版本和工坊来源。没有匹配的栈帧或存在多个同名重载时，助手会请求补充日志。模型不可用时仍可报告已核实的版本和方法。Steam 不可用时会尝试管理员放置在 `/opt/tml-channel/workshop-cache/<工坊ID>.zip` 的条目，名称映射可以写入同目录的 `names.json`。未缓存的请求进入五分钟重试队列。

用 .NET 10 SDK 构建分析器，将产物复制到 Linux 的 `/opt/tml-channel/inspector/` 并赋予 `ModInspector` 执行权限。独立的 systemd 服务通过本地套接字提供检查功能。

```sh
dotnet publish scripts/channel/ModInspector -c Release -r linux-x64 --self-contained true -o /opt/tml-channel/inspector
install -m 644 scripts/channel/tml-mod-inspect.socket scripts/channel/tml-mod-inspect@.service /etc/systemd/system/
systemctl daemon-reload
systemctl enable --now tml-mod-inspect.socket
```

部署的 tModLoader 索引位于 `/opt/tml-channel/loader/source.sqlite3`，来源为官方标签 `v2026.09.3.1` 的 `patches/tModLoader`、`ExampleMod` 及许可证。索引中的文件路径沿用上游仓库布局，`REVISION` 记录完整提交号。

## 频道故障自动修复

频道服务器设置 `TML_REPAIR_QUEUE=1` 后，将新故障帖保存在 `/var/lib/tml-channel/repair.sqlite3`，按帖子编号去重。将 `repair_queue.py` 安装到 `/opt/tml-channel/`。SSH 账号 `tml-repair-reader` 通过强制命令以服务用户身份运行该脚本，接收单行 JSON。支持探测、限时领取和回写处理结果。

GitHub Actions 工作流 `Repair channel bug reports` 在 Ubuntu 上按五分钟计划领取任务。它拉取最新 main，通过 AI Pixel 的 Responses API 调用 `gpt-6.2-sol`，在两个独立的 Linux 容器中对比修复前后的回归结果，再推送独立分支并创建 PR。报告证据不足或测试未验证修复时，原因记录在队列的 result 字段。API 或基础设施故障会重新排队。

工作流需要仓库 Secrets `CHANNEL_REPAIR_MODEL_KEY`、`CHANNEL_REPAIR_QUEUE_KEY`、`CHANNEL_REPAIR_QUEUE_HOST`、`CHANNEL_REPAIR_QUEUE_PORT` 和 `CHANNEL_REPAIR_HOST_KEY`，以及 Actions 创建 PR 的权限。计划任务从默认分支生效，GitHub 调度繁忙时可能延后。
