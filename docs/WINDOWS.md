# 云脑诊疗平台 AI 版 · Windows 启动

所有演示资料均虚构。本版使用独立项目 cloud-clinic-semantic 和端口 8090；不要删除旧版 8089 的卷。

## 获取工程

以下三种方式只选一种；执行完留在项目根目录。若目标目录已存在，请换一个新的目录名，不要删除或覆盖原目录。

**首次从 GitHub 获取（推荐）**：使用已获该私有仓库授权的 GitHub 账号，在 PowerShell 运行：
```powershell
git clone --branch development --single-branch https://github.com/IngridShin/cloud-clinic.git cloud-clinic-dev
cd cloud-clinic-dev
```

**已有 GitHub 工作副本**：在原项目根目录运行 `git remote get-url origin` 和 `git status --short`。仅当 origin 指向 IngridShin/cloud-clinic 的 GitHub 仓库，且工作区干净时执行：
```powershell
git switch development
git pull --ff-only origin development
```
如果没有本地 development 分支，先执行 `git fetch origin development`，再用 `git switch -c development FETCH_HEAD`。若有未提交改动、历史已分叉或 origin 指向本地 bundle，保留原目录，按「首次从 GitHub 获取」另开一份。不要强推，也不要运行 hard reset。

**没有 GitHub 访问权限、仅有已交付的离线包**：在下载 cloud-clinic-ai.bundle 的目录运行：
```powershell
git clone -b feature/ai-semantic-triage .\cloud-clinic-ai.bundle cloud-clinic-ai
cd cloud-clinic-ai
```

## 方法一：Docker Desktop（建议）

打开 Docker Desktop，等待引擎启动；`docker compose version` 应能显示版本。在上面项目目录执行 `.\Start-Clinic.ps1`，等待 Ready 后打开 **http://localhost:8090**。同机只需首次准备镜像、源码构建和 2.5 GB 模型；保留模型卷，复跑无需再次拉取。脚本创建或保留本机 .env；演示登录用 CLINIC_DEMO_PASSWORD，不要公开。脚本会先核对模型再预热，不会修改旧库。不需要再另装一份 Windows Ollama，也不需要购买 API Key。

如果 PowerShell 不允许脚本，在确认该文件来自本项目并检查内容后，从当前目录执行 `powershell -NoProfile -ExecutionPolicy Bypass -File .\Start-Clinic.ps1`，只对这次进程有效；不要修改系统策略。如果模型没拉下来，已下载的页面仍可按原规则运行；可重试或运行 `.\Start-Clinic.ps1 -NoAI`。排错：`docker compose --profile ai ps`，`docker compose logs --tail 40 backend ollama mysql`，`docker compose exec -T ollama ollama list`。不要上传真实输入或口令。首次演示前在目标机器实际走一遍 A17 与关闭 AI 的回退路径。

## 方法二：不用 Docker
需要 JDK 17、Maven 3.9、Node 22（含 npm）、MySQL 8；若要运行 AI，另装本地 Ollama。先用 `java -version`、`mvn -version`、`node -v`、`mysql --version` 检查。
1. 在 MySQL 客户端，用有权限的管理员账号创建**空的**本机库及演示应用账号。将示例中的中文占位替换为自己生成的长随机口令：
```sql
CREATE DATABASE cloud_clinic_ai CHARACTER SET utf8mb4;
CREATE USER 'clinic_ai'@'localhost' IDENTIFIED BY '替换为本机数据库演示口令';
GRANT SELECT, INSERT, UPDATE, DELETE ON cloud_clinic_ai.* TO 'clinic_ai'@'localhost';
```
2. 在**项目根目录**的新 PowerShell（不是 MySQL 提示符）初始化结构与相对日期模拟数据：
```powershell
mysql --default-character-set=utf8mb4 -u root -p cloud_clinic_ai -e "source database/schema.sql"
mysql --default-character-set=utf8mb4 -u root -p cloud_clinic_ai -e "source database/seed.sql"
```
只对新库执行一次；不要重复导入。若 MySQL 管理员账号不叫 root，替换该用户名。
3. 安装本机 Ollama 后，在单独窗口执行 `ollama pull qwen3:4b-instruct` 。维持本地服务；Java 会默认连 http://127.0.0.1:11434，核对与受测模型一致的摘要。查号目标和后端独立于模型；不启用时仍可手动选科。
4. 后端窗口：
```powershell
$env:CLINIC_DB_URL='jdbc:mysql://localhost:3306/cloud_clinic_ai?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true'
$env:CLINIC_DB_USER='clinic_ai'
$env:CLINIC_DB_PASSWORD=Read-Host '输入刚设置的本机数据库演示口令'
$env:CLINIC_DEMO_PASSWORD=Read-Host '输入不少于10位的虚构账号演示口令'
cd backend
mvn package
java "-Dloader.main=clinic.triage.Prewarm" -cp target/cloud-clinic-1.0.0.jar org.springframework.boot.loader.launch.PropertiesLauncher
mvn spring-boot:run
```
5. 前端窗口，从项目根目录运行：
```powershell
cd frontend
npm ci
npm run dev
```
打开命令列出的本机地址，通常是 **http://localhost:5173**。两个窗口保持打开；停止时分别按 Ctrl+C。IDE 不必参与。
## 演示身份与路线
- `demo01`：本人，账号编号 `u01` / 就诊人编号 `p01`；`demo02`：另一个人，可向 `p01` 发起代办申请。两者都可模拟患者本人。首启另有 demo03–demo21。
- `staff`：工作人员。上面所有账号使用你设置的演示口令，勿输入任何个人账号真实密码。
- **预约**：选时段 → 核对就诊人与报到卡 → 确认预约 → 我的预约 → 查看报到卡。**改约**：选目标时段 → 暂锁新号 → 核对差异后确认，原号才变为已改约。
- **代办**：demo02 的个人工作台提交向 p01 的申请 → demo01 登录、核对并授权 → demo02 保存常用就诊人、切换到 p01，再办理。本人名下可以看到代办记录，无授权者不能看到。
- **候补**：初始“周医生”时段只有 1 个号。先用 demo01 约满，再用 demo02 点“备选与候补”。demo01 退号后 demo02 会收到站内提醒；点击只重查余号，不会自动预约。
- **配置台**：使用 staff 登录，维护院区科室报到指引、医生、规则或排班；预览后才提交。种子数据是新建数据库当日起两天后的排班；过期请新发布排班，并设置正确查询日期。
## 验证边界
真实 MySQL + Java17 + Vue 浏览器链路在 Linux 隔离环境验证；当前交付不等于已在你的 Windows 或 Docker Desktop 上实机验证。用上述方法启动后只用虚构数据。
