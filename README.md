# 云脑诊疗平台 · 课程 Demo

**患者预约 → 挂号收费 → 门诊接诊 → 检查／检验 → 处置／发药 → 结诊**。按需走分支，不强制每个患者都做检查。本版另外支持**转住院申请 → 入院登记 → 状态查询**；申请和结诊是独立状态。使用虚构数据、模拟费用和虚构药品，不提供诊断、处方建议或实际医疗服务。

## 获取与启动（Windows）

建议用新目录获取 GitHub 的 `development` 分支，避免覆盖你现有的文件：
```powershell
git clone --branch development --single-branch https://github.com/IngridShin/cloud-clinic.git cloud-clinic-full
cd cloud-clinic-full
.\Start-Clinic.ps1 -NoAI
```
先启动 Docker Desktop。提示 **Ready**（包括岗位账号初始化完成）后打开 **http://localhost:8092**。上面是无需下载模型的业务体验模式；要验**真实 AI**，在同一目录运行 `.\Start-Clinic.ps1`，首次另外下载约 2.5 GB 的本地 Qwen 模型并预热。两种模式首次都需获取镜像与构建依赖。口令首次显示并存于本机 `.env`，不提交该文件。

若使用单独交付的 `cloud-clinic-complete.bundle`，把 clone 行换成 `git clone -b feature/clinic-complete .\cloud-clinic-complete.bundle cloud-clinic-full`，其余相同。macOS/Linux 则运行 `./Start-Clinic.sh --no-ai` 或 `./Start-Clinic.sh`。

完整版本使用独立 Compose 项目 **cloud-clinic-complete**、新数据库卷和 8092 端口，不自动迁移旧演示数据，不清除 8089–8091 的库。不要把旧版 .env 复制进新目录。日常停止用 `docker compose --profile ai stop`，保留数据。重复体验无需清库。

## 从哪里开始

- **演示**：[完整业务操作卡与验收步骤](docs/COMPLETE.md)。先用 `demo01` 为林医生东院区选一个时段，记下报到卡的预约号与就诊人号。退出后展开「院内岗位演示入口」，依次切换岗位。
- **代码**：[从预约按钮读到数据库](docs/READING-GUIDE.md)。关键 Java、Vue 和 SQL 带中文注释。前端 Vue 3，后端 Spring Boot 3 / Java 17，数据库 MySQL 8，36 张基础表及 1 个视图。
- **核对**：[本版场景与证据](docs/COMPLETE-QA.md) 对应最新版需求编号，不把旧 A19–A22 直接当成新版通过记录。
- [Windows 完整说明与不用 Docker 的方式](docs/WINDOWS.md) · [本地 AI、阈值和人工回退](docs/SEMANTIC.md) · [原预约验收](docs/ACCEPTANCE.md)。

本系统以实训可验证的子系统为边界，不做床位分配、住院医嘱、出院结算、真实支付、医保或药品库存。工程编写使用了 AI 辅助，运行时 AI 导诊仅作选科辅助。
