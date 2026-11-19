# 架构说明

本文补充 README 没展开的运行时细节，方便后续维护。

## 1. 组件关系

```
MainActivity (Compose)
  └─ AppGraph（手写 DI，进程级单例）
       ├─ Prefs            SharedPreferences
       ├─ AppPaths         所有目录布局
       ├─ Alkaid0Config    rootfs 内 /root/.config/alkaid0/config.json
       ├─ RootfsManager    安装 / 校验 / 升级 / 重置
       ├─ ContainerManager proot 进程与状态机
       ├─ AcpRepository    ACP 会话/消息缓存
       ├─ ChatController   发送、流式事件、错误处理
       └─ Notifications    通知渠道

Alkaid0Service (foreground, START_STICKY)
  └─ ContainerManager.state.collect → 通知文案
```

`ContainerManager` 是唯一能改容器状态的地方，UI 与服务都只读它的 `StateFlow`：

```
Stopped → Starting → Running → Stopping → Stopped
                ↘ Failed（附最后 120 行输出）
```

## 2. 目录布局（AppPaths）

| 路径 | 用途 |
| --- | --- |
| `files/rootfs/` | Alpine 根文件系统，proot 的 `-r` |
| `files/rootfs.installing/` | 安装暂存目录，校验通过后 rename |
| `files/workspace/` | 默认 workspace，bind 到容器内 `/workspace` |
| `noBackup/runtime/` | 生成的 `resolv.conf`、`hosts`、`tmp`、`shm` |
| `cache/container/proot/` | `PROOT_TMP_DIR` |
| `noBackup/logs/` | `launcher.log`、`container.log` |
| `files/alkaid0/etc/` | `config.json` + venv，绑定到容器内 `/etc/alkaid0` |
| `files/alkaid0/log/` | 服务端日志，绑定到容器内 `/var/log/alkaid0` |

`noBackup` 用于运行期生成物与日志：它们可随时重建，不应参与备份。

## 3. proot 启动

`ProotCommand.build()` 产出 argv 与环境变量，`ContainerManager` 用
`ProcessBuilder` 启动。要点：

- `--kill-on-exit`：父进程退出时清掉全部子进程，避免孤儿 proot。
- `--link2symlink`：Android 文件系统不支持部分硬链接场景，用软链代替。
- `-0`：以 root（映射到应用 uid）身份进入容器，否则 apk 包安装的 rootfs 权限不可用。
- `PROOT_LOADER` 指到 `nativeLibraryDir/libproot-loader.so`；`libproot.so` 本身也从
  `nativeLibraryDir` 执行，这是 API 29+ W^X 限制下唯一可靠的位置。
- `PROOT_NO_SECCOMP=1` 是可选的兼容开关（部分内核 seccomp 会拦截 ptrace）。
- 环境变量只保留 guest 需要的项，主动删除 `ANDROID_ROOT`、`LD_PRELOAD` 等。
- `-b files/alkaid0/etc:/etc/alkaid0`、`-b files/alkaid0/log:/var/log/alkaid0`：把 alkaid0
  的“系统安装版”配置/日志路径指向应用私有目录；配置目录可写，venv 就建在这里。
- `ALKAID0_CONFIG_PATH=/etc/alkaid0/config.json`、`ALKAID0_LOG_PATH=/var/log/alkaid0/log.log`；
  手动在容器内启动 `alkaid0` 时同样生效。
- `ALKAID0_DISABLE_SANDBOX=true`：proot 本身已经隔离文件系统，内层 mount namespace /
  landlock 沙盒在 ptrace 容器里不可用，必须显式关闭。
- 启动脚本在 exec 前把 rootfs 里预热的 `/root/.config/alkaid0/venv` 软链到
  `/etc/alkaid0/venv`，这样换配置路径不会失去离线依赖。

启动后就绪探测是 TCP connect `127.0.0.1:<port>`（超时 90s）。选择 TCP 而不是 HTTP
是因为端口开放即代表 WebSocket 服务 accept 可用，避免额外请求干扰服务端日志。

## 4. rootfs 安装与升级

1. 读取 `assets/rootfs/<abi>.info` 的 `alkaid0`、`python`、`alpine` 拼成 tag。
2. 与 `Prefs.installedRootfsTag` 比较，不同则视为需要升级。
3. 解压到 `rootfs.installing`：`TarExtractor` 流式读取 gzip，保留 mode、mtime、
   软链/硬链，处理 PAX/GNU long name。
4. 校验存在 `etc/alkaid0-android-release` 与 `usr/local/bin/alkaid0`。
5. 删除旧 `rootfs`，rename 暂存目录（同分区，失败时退化为递归复制）。
6. 重新生成默认 config（保留已有 config 时不会覆盖），更新 tag。

升级不会动 `files/workspace`；`resetAlkaid0Data()` 清 `files/alkaid0`（配置、venv、日志）、
旧版 rootfs 内的配置目录与 `root/.cache`，但保留 rootfs 系统本身。

## 5. 认证与 ACP

- 端口默认 7433，可在设置里改；key 为 24 字节随机十六进制。
- `ProotCommand` 在启动前确保 `config.json` 的 server 段与 Prefs 一致。
- `AcpClient` 用 OkHttp WebSocket 连接 `ws://127.0.0.1:<port>/ws?key=<key>`，
  使用 kotlinx.serialization 处理 JSON-RPC 风格消息。
- 断线由 `AcpRepository` 负责重连；容器重启后需要重新连接（`Alkaid0Service` 在
  `onDestroy` 里主动 disconnect）。

## 6. 日志

- `LogBus` 是进程内广播，同时把 `LAUNCHER` 行追加到 `launcher.log`。
- 容器 stdout/stderr 合并后逐行进入 `LogBus`，环形缓冲保留 120 行供失败详情展示。
- `LogsScreen` 订阅 `LogBus`，展示最近日志并提供复制。

## 7. 构建链

```
toolchain/fetch-proot.sh   → app/src/main/jniLibs/<abi>/libproot*.so
toolchain/build-rootfs.sh  → app/src/main/assets/rootfs/<abi>.rootfs + .info
./gradlew assembleDebug    → 合并 assets/jniLibs → APK
```

rootfs 使用 `docker export` 导出为扁平 tar（不含容器元数据），再 `gzip -9`。
Dockerfile 里的 `SLIM=1` 只影响可选工具，不影响 alkaid0 运行所需的
python3、venv、git、curl。

## 8. 失败模式

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| 启动即失败，日志提示缺少 libproot.so | jniLibs 未打包或 ABI 不匹配 | 确认 `abiFilters` 与设备 ABI |
| 90s 未监听端口 | 配置错误 / venv 损坏 / 端口冲突 | 看日志末尾，必要时重置 rootfs |
| `EXEC` 相关错误 | rootfs 解压丢了执行位 | 重新安装 rootfs |
| 容器反复重启 | 服务端崩溃 | 关掉自动重启，抓 `container.log` |
