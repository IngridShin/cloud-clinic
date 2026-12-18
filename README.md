# 云脑诊疗平台 · Cloud Clinic
单院多院区的**智能导诊与预约挂号课程实训**。包含可运行的 Vue 3 页面、Spring Boot 3 服务和真实 MySQL 8 事务，不是静态原型。只使用虚构账号、排班和演示口令；不提供诊断、支付、处方、短信或真实身份认证。
本分支使用独立的 Compose 项目名、数据卷和本机端口 8089，从空库及虚构种子初始化；不迁移旧库，也不要删除旧卷。[关系设计与复核](docs/NORMALIZATION.md)。
## 在 Windows 上运行
已有 Docker Desktop 时，在项目根目录打开 PowerShell，执行 **`.\Start-Clinic.ps1`**。脚本仅首次自动生成本地口令，保留已有数据库；启动后访问 `http://localhost:8089`。`demo01`、`demo02`、`staff` 分别演示患者、家属、工作人员。
[Windows 完整指南](docs/WINDOWS.md) 包含不依赖脚本的 Docker 命令、纯 JDK17/MySQL8/Node22 手动启动、排错和操作路线。Linux/macOS 也可复制 `.env.example` 为 `.env`，填写三个不同的随机密码，然后运行 `docker compose up --build -d`。不要提交 `.env`、数据库文件或真实信息。
## 演示路径
1. **查询与预约**：辅助选科或直接筛选 → 同科医生比较 → 核对时段和就诊人 → 唯一预约编号、报到卡 → 截止前退号。
2. **安全改约**：原预约 → 暂锁目标名额 → 核对新旧差异和倒计时 → 确认，才切换预约。可刷新找回暂锁；响应未知时查询原操作键。
3. **代办与候补**：申请、本人确认授权、保存常用就诊人 → 代办。满号可以只放宽许可条件寻找备选，或订阅提醒，释放名额时通知但不自动占号。
4. **后台**：工作人员预览后发布或调整科室、医生、规则、排班、容量、截止时间和报到指引。科室停用不追溯已有预约。
## 开发与回归
- [架构和需求映射](docs/IMPLEMENTATION.md) / [验收矩阵、结果和限制](docs/ACCEPTANCE.md)。
- `backend/`：Java 17，`mvn package` 运行 JUnit 并生成可执行 JAR；`frontend/`：Node 22，`npm ci && npm run build`。SQL 和仅虚构的种子在 `database/`。
- Linux 有可执行的 MySQL 8 服务端/客户端、Java 17、Python 3 时，构建后在仓库根目录运行 `bash tests/local-mysql.sh`。它新建自己的临时数据库并做 HTTP 冒烟和 20 人争抢，不接触既有业务库。
- 完整回归：`CLINIC_FULL_TEST=1 bash tests/local-mysql.sh`。再加 `CLINIC_BROWSER_TEST=1` 启动真实 Chromium；需先在 frontend 执行 `npm ci`，并安装 Python Playwright 及兼容 Chromium（可用 `QA_CHROMIUM` 指定路径）。用 `CLINIC_TEST_DB_PORT`、`CLINIC_PORT`、`CLINIC_TEST_UI_PORT` 可调整测试端口。
- 运行时锁序、重复提交、授权、通知及测试证据见上方矩阵。仓库定位为课程演示，不是生产医疗软件。
