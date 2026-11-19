# alkaid0 for Android

[![构建与打包](https://github.com/cxykevin/alkaid0-for-android/actions/workflows/build.yml/badge.svg)](https://github.com/cxykevin/alkaid0-for-android/actions/workflows/build.yml)

把 [alkaid0](https://github.com/cxykevin/alkaid0) coding agent server 装进 Android 应用：
APK 里自带一套完整的 Alpine Linux rootfs（Python 3.14 + alkaid0 服务端 + 预热的
IPython/openai/dynworkflow 虚拟环境 + git/vim/curl 等工具），App 通过 **proot**
在无 root 设备上把它跑起来，前台服务托管进程，界面是原生 Jetpack Compose 写的聊天客户端，
通过 alkaid0 的 ACP（WebSocket）协议与容器内服务通信。

不需要 Termux，不需要 root，也不需要设备上安装任何额外组件。

## 下载

到 [Releases](https://github.com/cxykevin/alkaid0-for-android/releases) 下载与设备架构对应的 APK：

| 文件 | 适用设备 |
| --- | --- |
| `alkaid0-android-arm64-v8a-release.apk` | 绝大多数手机 / 平板 |
| `alkaid0-android-x86_64-release.apk` | x86_64 模拟器或设备 |

每个 Release 同时提供对应的 `*.debug.apk`、R8 混淆映射 `*.mapping.txt` 和
`SHA256SUMS.txt`。APK 已内置 rootfs，首次启动不需要联网下载运行时。

## 特性

- **开箱即用**：首次启动引导配置模型与 API Key，随后自动解压 rootfs 并启动容器。
- **精简 Linux 用户态**：Alpine + bash + git + vim + python3 + pip + venv + ripgrep/fd/jq/curl，
  默认不带 GCC/node/cmake（需要编译时用 `PROFILE=full` 重新构建）。
- **离线可用**：Python 依赖在构建镜像时装好，首次启动不依赖 PyPI 网络。
- **原生界面**：Compose Material3 聊天、会话列表、日志、配置编辑、设置，不套 WebView。
- **进程托管**：`specialUse` 前台服务 + 可选 partial wake lock，负责启动/停止/重启、日志采集、
  崩溃退避重启；退出界面不会杀掉 agent。
- **多架构**：`arm64-v8a` 与 `x86_64` 各自内置对应架构的 rootfs 与 proot 二进制。
- **数据在沙箱内**：rootfs、workspace、日志、配置全部位于应用私有目录；可选把 `/sdcard` 绑进容器。

## 架构

```
┌────────────────────────── App (Kotlin / Compose) ─────────────────────────┐
│ SetupScreen → SessionsScreen → ChatScreen / SettingsScreen / LogsScreen   │
│        │                                                                  │
│  ChatController ── AcpRepository ── AcpClient (OkHttp WebSocket)          │
│        │                                    ws://127.0.0.1:7433?key=…      │
│  Alkaid0Service (foreground, specialUse + wake lock)                      │
│        │                                                                  │
│  ContainerManager: 启动 proot、探测端口、读取输出、崩溃退避重启            │
│  RootfsManager:    assets/rootfs/<abi>.rootfs → files/rootfs（先暂存校验）│
│  ProotCommand:     生成 argv/env（bind /dev /proc /sys /dev/shm …）        │
└──────────────────────────────────┬────────────────────────────────────────┘
                                   │
                    ┌──────────────▼──────────────┐
                    │  Alpine rootfs (APK assets)  │
                    │  python3 + alkaid0 + venv    │
                    └──────────────────────────────┘
```

关键设计：

- **proot 从 `nativeLibraryDir` 执行**：Android 10+ 禁止从应用可写目录 `execve`，所以
  `libproot.so` / `libproot-loader.so` 作为 `jniLibs` 打包（`useLegacyPackaging = true`），
  运行时直接使用系统解压出来的可执行文件，`PROOT_LOADER` 指向同目录的 loader。
- **rootfs 先解压到 `files/rootfs.installing`**，校验 `etc/alkaid0-android-release` 与
  `usr/local/bin/alkaid0` 后再原子替换 `files/rootfs`，安装失败不会破坏已可用的容器。
- **认证**：每个安装生成 24 字节随机 key，同时写入 SharedPreferences 与容器内
  `config.json`，WebSocket URL 形如 `ws://127.0.0.1:7433/ws?key=<key>`。
- **网络**：`RuntimeFiles` 从 `ConnectivityManager` 读取当前 DNS 生成 `/etc/resolv.conf`，
  并生成 `/etc/hosts`、`/dev/shm`；所有监听都在 loopback，不暴露局域网。
- **服务就绪判定**：`ContainerManager` 在 90s 内轮询 TCP 端口，成功才进入 `Running`，
  否则杀掉进程并记录最后 120 行输出。

## 目录结构

```
app/src/main/kotlin/top/cxykevin/alkaid0/android/
  MainActivity.kt        Compose 入口与导航
  AppGraph.kt            手写依赖图
  core/
    ContainerManager.kt  proot 生命周期、端口探测、退避重启
    ProotCommand.kt      proot argv/env 构造
    RootfsManager.kt     rootfs 安装/校验/升级/重置
    TarExtractor.kt      流式解压 tar.gz（保留权限、软/硬链接）
    RuntimeFiles.kt      resolv.conf / hosts / 目录权限
    Alkaid0Config.kt     config.json 读写与模型配置
    Prefs.kt             SharedPreferences（端口、key、开关）
    acp/                 ACP WebSocket 客户端与仓库层
  ui/                    Setup / Sessions / Chat / Settings / Logs / ConfigEditor
  service/               Alkaid0Service、BootReceiver、Notifications
app/src/main/assets/rootfs/
  <abi>.rootfs           rootfs 资产（构建产物，不入库）
  <abi>.info             sha256、python/alkaid0 版本（构建产物）
app/src/main/jniLibs/    proot 二进制（arm64-v8a / x86_64）
toolchain/
  build-rootfs.sh        构建并导出 rootfs 资产
  fetch-proot.sh         拉取 Termux proot 二进制
  proot.lock             固定 proot 版本与校验和
  alkaid0.version        内置的 alkaid0 Release 版本（唯一来源）
  rootfs/Dockerfile      rootfs 镜像定义
docs/ARCHITECTURE.md     更详细的设计说明
.github/workflows/build.yml  构建 / 测试 / 发布流水线
```

## 构建

### 依赖

- JDK 17+、Android SDK（compileSdk 36 / build-tools 36）
- Docker（构建 rootfs 用）
- `qemu-user-static` + binfmt（只有在 x86 主机上构建 `arm64` rootfs 时需要）
- `jq`、`curl`、`unzip`、`binutils`（`ar`/`readelf`）、`xz-utils`（`fetch-proot.sh` 用）

仓库**不内置 alkaid0 服务端二进制**。rootfs 构建时会读取
`toolchain/alkaid0.version`，按其中的版本号从 GitHub Release 的
`v<版本>` tag 现场下载对应架构的资产（不是 `latest`，也不是 git HEAD）。
Gradle 的 `BuildConfig.ALKAID0_VERSION` 也读取同一个文件，因此升级 alkaid0
只需改这一行，App 与 rootfs 不会出现版本漂移。

### 1. 拉取 proot

```bash
./toolchain/fetch-proot.sh            # 两个架构
./toolchain/fetch-proot.sh arm64      # 只拉一个
```

脚本按 `toolchain/proot.lock` 固定版本下载 Termux 的 `proot` 包，校验 sha256 后把
`libproot.so` / `libproot-loader.so` 放进 `app/src/main/jniLibs/<abi>/`。

注意：仓库里已提交这两个二进制；只有升级 proot 版本时才需要重跑。

### 2. 构建 rootfs 资产

```bash
./toolchain/build-rootfs.sh amd64     # 本机可直接运行的架构
./toolchain/build-rootfs.sh arm64     # 需要 qemu binfmt（CI 里跑）
./toolchain/build-rootfs.sh all
```

产物：`app/src/main/assets/rootfs/<abi>.rootfs` 与 `<abi>.info`。默认 `PROFILE=minimal`
约 **86 MB**（解压后约 226 MB），保留 python3 + venv + git + vim + 常用命令；
`PROFILE=full ./toolchain/build-rootfs.sh …` 才会带上 GCC/node/cmake 等工具链（约 292 MB）。

`.info` 中的 `sha256` 用于发布时核对下载/上传的资产，应用侧只校验 rootfs 内的
`/etc/alkaid0-android-release` 与关键可执行文件。

### 3. 打包 APK

```bash
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

`noCompress += "rootfs"`：rootfs 资产本身是 gzip 流，打包时不再二次压缩。
资产扩展名必须是 `.rootfs` 而不是 `.tar.gz`——AGP 的 asset merge 会把 `.gz` 文件自动解压，
导致 APK 里出现 800 MB 的裸 tar 且应用按原路径找不到文件。
Release 在没有配置正式签名时回退到 debug keystore，方便本地验证；正式发布请配置
`ANDROID_KEYSTORE_FILE` / `ANDROID_KEYSTORE_PASSWORD` / `ANDROID_KEY_ALIAS` /
`ANDROID_KEY_PASSWORD` 四个环境变量（CI 里对应同名 secrets）。

## 持续集成

`.github/workflows/build.yml` 在 push / PR / tag 时执行完整流水线：

1. **check**：不打包 rootfs 的快速编译、单元测试与 Android Lint；
2. **build**：`arm64-v8a` 与 `x86_64` 两个矩阵任务并行，各自构建 rootfs、
   Debug 与 Release APK，上传 APK、`mapping.txt` 与校验和；
3. **publish**：推送 `v*` tag（或发布 Release）时，把两个架构的 APK 与
   `SHA256SUMS.txt` 附加到 GitHub Release。

正式签名需要在仓库 secrets 中配置：

- `ANDROID_KEYSTORE_BASE64`：keystore 文件的 base64
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`
- `ANDROID_KEY_PASSWORD`

未配置时流水线仍可跑通，但 Release APK 使用 debug 签名。

## 运行时行为

1. `SetupScreen` 收集 API Base URL、API Key、模型，写入 `files/alkaid0/etc/config.json`
   （容器内对应 `/etc/alkaid0/config.json`；同目录下的 `venv` 在首次启动时由 alkaid0 创建）。
2. 启动 `Alkaid0Service`（前台服务）；未安装 rootfs 时先执行 `RootfsManager.install()`。
3. `ProotCommand.build()` 生成：

   ```
   proot --kill-on-exit --link2symlink -0 -r <files/rootfs> \
     -b /dev -b /proc -b /sys -b /dev/urandom:/dev/random \
     -b <runtime>/resolv.conf:/etc/resolv.conf -b <runtime>/hosts:/etc/hosts \
     -b <runtime>/shm:/dev/shm -b <files/workspace>:/workspace \
     -b <files/alkaid0/etc>:/etc/alkaid0 -b <files/alkaid0/log>:/var/log/alkaid0 \
     [ -b /sdcard:/sdcard ] -w /workspace \
     /bin/sh -lc 'mkdir -p /etc/alkaid0 /var/log/alkaid0; \
       [ -e /etc/alkaid0/venv ] || ln -s /root/.config/alkaid0/venv /etc/alkaid0/venv; \
       exec /usr/local/bin/alkaid0'
   ```

   环境变量同时固定为 `ALKAID0_CONFIG_PATH=/etc/alkaid0/config.json`、
   `ALKAID0_LOG_PATH=/var/log/alkaid0/log.log`、`ALKAID0_DISABLE_SANDBOX=true`，
   并确保 `config.json` 的 server 段与 Prefs 一致。`/etc/alkaid0` 与 `/var/log/alkaid0`
   都是应用私有目录的 bind mount，rootfs 升级不会动它们；venv 指回 rootfs 里预热好的那份。

4. `ProcessBuilder` 启动进程，stdout/stderr 合并后写入日志总线与 `launcher.log`。
5. 端口就绪后 UI 通过 ACP 连接，加载会话列表与聊天记录。
6. 进程异常退出且开启自动重启时，按 1.5s × 次数（上限 30s）退避重启，最多 5 次；
   运行超过 60s 后计数清零。

## 已知限制

- proot 是用户态拦截，**性能低于原生**；编译大项目会明显变慢，跑 Python/Node 脚本足够。
- 需要 `ptrace`/`setuid` 的工具（`sudo`、`su`）在 proot 内不可用。
- 默认 rootfs 约 86 MB；若自行用 `PROFILE=full` 构建，会回到 ~292 MB，需要
  Play Asset Delivery 或缩小分发范围。
- 默认镜像不含 GCC/node/cmake，容器内不能就地编译 C 扩展或运行 Node 工具；
  需要时用 `PROFILE=full` 重新构建。
- 仅支持 64 位 ABI（`arm64-v8a` / `x86_64`）；32 位设备会在启动前被明确拒绝。
- 部分厂商 ROM 会限制前台服务/唤醒锁，长时间运行请在系统设置里允许后台活动。

## 许可

本项目以 [GNU General Public License v3.0](LICENSE) 发布，与上游
[alkaid0](https://github.com/cxykevin/alkaid0) 保持一致。

rootfs 内的 Alpine 包、Python 依赖与 Termux proot 二进制分别遵循各自许可；
alkaid0 服务端二进制不随仓库分发，构建时从上游 Release 获取。
