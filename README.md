# 任务管理系统

局域网自用的任务管理工具：Node.js 后端 + 单页前端，支持 AI 解析文本/图片自动生成任务，附带 Android WebView 客户端。

无需数据库，数据以 JSON 文件形式存放在 `data/` 目录，部署到 NAS、树莓派或任意一台常开的小机器即可使用。

## 功能特性

- **任务管理**：新增、编辑、删除任务，点击状态在「未开始 → 进行中 → 已完成」之间切换
- **任务字段**：项目名称、主要工作内容（支持多条子项分别勾选完成）、开始日期、截止日期、负责人、备注
- **统计概览**：顶部实时显示任务总数与各状态数量
- **多条件筛选**：按项目名称、负责人、状态组合筛选
- **AI 智能导入**：
  - 文本模式：粘贴会议纪要、工作安排、聊天记录，自动拆解为结构化任务
  - 图片模式：上传截图/手写笔记照片，浏览器端先用 Tesseract.js 做本地 OCR，再把识别出的文字交给 AI 解析（因此不要求模型支持多模态）
- **导入导出**：任务数据可导出为 TXT；导入支持 TXT 与 JSON 两种格式
- **AI 配置**：在设置页填写服务商、模型、API Key、接口地址，兼容所有 OpenAI 格式的接口
- **Android 客户端**：WebView 壳应用，填写服务器地址即可使用，并支持从服务端下载新版 APK 升级
- **版本管理**：`version-bump` 脚本一键同步 `package.json`、页面版本号与 Android 清单

## 技术栈

| 层 | 说明 |
| --- | --- |
| 后端 | Node.js 18+、Express 4、cors |
| 前端 | 单文件 HTML + 原生 JS，图标/OCR 走 CDN |
| 存储 | JSON 文件（`data/tasks.json`、`data/config.json`） |
| 部署 | Docker / Docker Compose |
| 客户端 | Android（WebView + 原生下载逻辑，aapt2 + javac + d8 手工构建） |

## 目录结构

```
.
├── app.js                  # 后端入口（静态页面 + REST API + AI 代理）
├── 任务管理系统.html        # 单页前端
├── logo.png                # 页面 Logo
├── package.json            # 依赖与脚本
├── version-bump.js         # 版本号自动递增脚本
├── Dockerfile
├── docker-compose.yml
├── .dockerignore
├── .gitignore
├── README.md
├── LICENSE
├── android/
│   ├── build.ps1           # APK 构建脚本（Windows PowerShell）
│   ├── AndroidManifest.xml
│   ├── java/               # MainActivity 等源码
│   └── res/                # 图标与字符串资源
└── data/                   # 运行时生成，已被 git 忽略
    ├── tasks.json
    └── config.json         # 含 API Key，切勿提交
```

## 快速开始

### 方式一：直接运行

```bash
npm install
npm start
```

默认监听 `9090`，可通过环境变量修改：

```bash
PORT=8080 npm start
```

Windows PowerShell 下写成 `$env:PORT=8080; npm start`。

浏览器访问 `http://localhost:9090` 即可。

### 方式二：Docker Compose

```bash
docker compose up -d --build
```

配置文件见 [docker-compose.yml](docker-compose.yml)：端口 `9090`，数据目录挂载为 `./data:/app/data`，容器随系统自启。

也可以用 npm 脚本一键递增版本并重建：

```bash
npm run deploy
```

### 方式三：部署到 ARM64 设备（NAS / 软路由）

在 x86 机器上交叉构建 ARM64 镜像并导出：

```bash
docker buildx build --platform linux/arm64 -t task-manager:1.0-arm64 --load .
docker save -o task-manager-arm64.tar task-manager:1.0-arm64
```

把 tar 包传到设备后加载并启动：

```bash
docker load -i task-manager-arm64.tar
docker run -d --name task-management-system \
  --restart unless-stopped \
  -p 9090:9090 \
  -v "$(pwd)/data:/app/data" \
  -e TZ=Asia/Shanghai \
  task-manager:1.0-arm64
```

启动后访问 `http://<设备IP>:9090`。升级时重新 `docker load` 新镜像并重建容器即可，`data/` 目录不受影响。

## 配置 AI

打开页面右上角「设置 → AI 设置」，填写：

| 配置项 | 说明 |
| --- | --- |
| AI 服务 | 服务商标识，默认 `deepseek` |
| 模型 | 如 `deepseek-chat`，普通文本模型即可满足全部内置功能 |
| API Key | 填写后保存，服务端不会回传明文，只显示「已配置」 |
| 接口地址 | OpenAI 兼容地址，如 `https://api.deepseek.com/v1` |

Key 以明文保存在 `data/config.json`，请确保该文件不进入版本库、不随数据导出外泄。

## 构建 Android 客户端

依赖：JDK 17、Android SDK（`platforms/android-35`、`build-tools/36.0.0`），并设置 `JAVA_HOME` 与 `ANDROID_HOME`（未设置时脚本会回退读取 `ANDROID_SDK_ROOT`）。

```powershell
powershell -ExecutionPolicy Bypass -File android\build.ps1
```

脚本会先把源码复制到 `%TEMP%` 再构建，以规避 aapt2 不支持中文路径的问题，因此项目放在中文目录下也能正常打包。APK 最低支持 Android 7.0（`minSdk 24`），目标版本 34。

签名相关：

- 证书默认读取 `android/release.keystore`，不存在时会自动生成，但生成同样需要先提供签名密码；
- 密码优先读环境变量 `KEYSTORE_PASS`，其次读 `android/keystore.properties` 中的 `storePassword`，两者都没有时脚本直接报错退出；
- 这两个文件都已被 `.gitignore` 排除，请不要提交。

构建产物输出到项目根目录，命名格式 `TaskManager-v<版本号>.apk`。同时生成的 `.idsig` 是 APK Signature Scheme v4 的签名文件，仅用于增量安装，缺失不影响正常安装。

## 版本管理

```bash
npm run bump          # patch +1（1.0.10 → 1.0.11）
node version-bump.js minor
node version-bump.js major
```

脚本会同步更新 `package.json`、页面「关于系统」中的版本号与构建日期，以及 `android/AndroidManifest.xml` 的 `versionCode` / `versionName`。

## API 一览

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/tasks` | 获取全部任务 |
| POST | `/api/tasks` | 新增任务 |
| PUT | `/api/tasks/:id` | 更新任务 |
| DELETE | `/api/tasks/:id` | 删除任务 |
| PUT | `/api/tasks/:id/status` | 循环切换任务状态 |
| GET | `/api/config` | 获取 AI 配置（Key 已脱敏） |
| POST | `/api/config` | 保存 AI 配置 |
| POST | `/api/ai/parse` | 文本解析为任务（图片模式经 OCR 后也走此接口） |
| POST | `/api/ai/parse-image` | 图片识别并解析为任务（备用，当前前端未调用） |
| POST | `/api/ai/import` | 批量导入任务 |
| GET | `/api/app/download` | 下载根目录下最新的 APK |

除下载接口外均返回 JSON。接口无鉴权，请务必只在可信网络中使用。

## 数据与备份

所有数据都在 `data/` 目录：

- `tasks.json`：任务列表
- `config.json`：AI 配置（含 API Key）

备份只需拷贝整个 `data/` 目录：

```bash
cp -r data data-backup-$(date +%F)
```

## 安全说明

### SSRF（服务端请求伪造）

**位置**：[app.js](app.js) 中 `POST /api/config` 写入的 `ai.apiBaseUrl`，由 `callLLM()` 读取并在服务端发起请求。

**原理**：AI 接口地址不是固定写死的，而是由用户配置保存到 `data/config.json`，服务端随后拼上 `/chat/completions` 直接发起请求。也就是说，**谁能够调用 `POST /api/config`，谁就能让服务器向任意地址发起 POST 请求**，并携带 `Authorization: Bearer <已配置的 API Key>`。

**影响**：

- 可把请求指向内网中其他 HTTPS 服务（如路由器、NAS 管理页、企业网关），用于端口/服务探测；
- 目标返回内容会被部分回显：解析失败时 `/api/ai/parse` 会返回 `rawPreview`（前 300 字符），请求报错时错误信息也会回传前端，因此存在**有限的数据读取**能力；
- 无法直接读取本机文件，也不支持 `http://`（代码固定使用 `https` 模块），影响范围有限。

**利用前提**：攻击者需要能访问本服务并成功修改配置。由于本项目默认无登录鉴权，一旦服务被暴露到公网或不可信网络，这个前提就成立。

**当前已缓解的部分**：

- 仅支持 HTTPS 协议，无法请求任意 `http://` 内网地址；
- CORS 已限制为同源 + 显式白名单（`CORS_ORIGINS`），普通网页无法跨域修改配置；
- `/data` 等目录不再被静态托管，配置文件和 API Key 无法被直接下载。

**部署建议**：

1. **只在内网使用，不要把 9090 端口映射到公网**；
2. 如需外网访问，请在前面加带认证的反向代理（Nginx basic auth、Authelia 等）；
3. 不与其他不可信应用共用同一网段；
4. 如后续需要进一步收紧，可增加 `AI_BASE_ALLOWLIST` 环境变量，只允许请求指定域名。

### 其他已知限制

- **无鉴权**：所有 API 对能访问端口的用户完全开放，请勿暴露到公网。
- **明文传输**：前端与 Android 客户端默认使用 HTTP（`usesCleartextTraffic="true"`），局域网内可能被嗅探。
- **API Key 存储**：以明文保存在 `data/config.json`，该目录已在 `.gitignore` 和 `.dockerignore` 中排除，请勿提交到仓库。
- **签名证书**：`android/release.keystore` 与 `android/keystore.properties` 已被 `.gitignore` 排除，请自行妥善保管。

## 许可证

本项目采用 [MIT 许可证](LICENSE)，可自由使用、修改和分发，请保留版权声明。

页面 Logo（`logo.png`）等视觉素材不在许可证覆盖范围内，如无特别说明请勿单独商用。
