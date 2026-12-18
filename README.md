# 云脑诊疗平台 · Cloud Clinic

单院多院区的智能导诊与预约挂号课程 Demo：Vue 3、Spring Boot 3、MySQL 8。只使用虚构资料，不作诊断或治疗，不自动预约。本版包含数据库规范化与 **AI 辅助选科**。AI 部分只扩展 F03 / UC01 / M3，不再改动规范化后的业务表、预约权限或事务。工程验收材料中标注的 `f185412`、`dc77b1e`、`fce8e97` 是离线验收包中的提交号；GitHub 保留既有 `development` 提交历史，按相同文件内容同步。

## 在 Windows 上打开

1. 首次从 GitHub 获取：用有该私有仓库权限的账号，在 PowerShell 执行 `git clone --branch development --single-branch https://github.com/IngridShin/cloud-clinic.git cloud-clinic-dev`，再执行 `cd cloud-clinic-dev`。请使用新的目标目录。已有 GitHub 工作副本或只有离线 bundle，请按 [Windows 指南：选择获取方式](docs/WINDOWS.md#获取工程) 操作，不要覆盖原目录。
2. 启动 Docker Desktop（Linux 容器）。在仓库根目录的 PowerShell 运行 **`.\Start-Clinic.ps1`**。首次需联网下载镜像、构建依赖和约 2.5 GB 模型，请等到终端显示 Ready；启动脚本只在首次生成本机演示口令。已有缓存和模型卷时不必重新拉取权重。
3. 打开 **http://localhost:8090**，在「选科与医生比较」展开「AI 辅助选科」。输入 **上次来过，这回想再约一次**。得到候选后点「确认科室并查号」；此时只查号，不占号。可不登录、切换到手动选择或用原标签入口。为识别默认网络超时与实际推理，可对照 [AI 验收记录](docs/AI-VERIFICATION.md)。
4. 只想先体验原预约业务：`.\Start-Clinic.ps1 -NoAI`。AI 入口会说明未启用并提供手动入口。停止用 `docker compose --profile ai stop`，不要删除卷。

默认运行时使用已锁定的 Qwen 权重、0.90 标签阈值与 3 秒超时；冷机先预热，超时仍可手动查号。

此分支使用独立 Compose 项目 **cloud-clinic-semantic**、独立数据库与模型卷、默认端口 **8090**。不会迁移或覆盖原规范化版的 8089 数据。如果 8090 已占用，只改新项目的 `.env` 中 `CLINIC_WEB_PORT`。
[Windows / 非 Docker 安装和排错](docs/WINDOWS.md) · [AI 接口、配置与验收复现](docs/SEMANTIC.md)

## 还能体验什么

- **查询与预约**：直接选科或按规则标签匹配 → 查询号源与医生对比 → 核对就诊人和时段 → 预约编号、报到卡、退号。
- **安全改约**：先暂锁目标名额 → 核对差异与倒计时 → 用户确认后才切换。丢失响应先回查原操作。
- **代办与候补**：双方确认代办授权。满号可查备选或订阅余号提醒，不自动下单。
- **工作人员**：用 staff 登录配置台维护科室、医生、规则版本及排班；患者演示账号 demo01–demo21。演示口令由本地脚本生成。

## 工程与测试

`backend/`（Java 17 与 Maven）、`frontend/`（Node 22 与 npm）、`database/`（DDL 和虚构种子）、`tests/`（JUnit 之外的 SQL/API/真实浏览器测试）。`mvn package` 和 `npm ci && npm run build` 分别在前后端目录执行。

[历史基线的架构映射](docs/IMPLEMENTATION.md)、[历史验收矩阵 A01–A16](docs/ACCEPTANCE.md)、[关系设计 N01–05](docs/NORMALIZATION.md) 保留原受测版本及结果。**AI 是 A17/A18 的新入口，不能用原 A01 充当真实模型证据。** 本次扩展的实现和测试材料使用了 AI 辅助。系统运行时使用的 Qwen 与编写代码的工具是两回事。

本分支单独的 [验收记录](docs/AI-VERIFICATION.md) 与 [阈值实验材料](tests/ai/) 区分真实 Qwen、故障桩以及未在 Windows 实测的部分。
