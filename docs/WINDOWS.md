# Windows 11 本机启动
所有数据都是虚构的。**只有本机演示使用，不能作为真实医院系统上线。** 如果拿到的是 `.bundle`，在放置它的目录运行 `git clone -b feature/normalize-clinic-data .\cloud-clinic-normalized.bundle cloud-clinic`，然后 `cd cloud-clinic`。已经克隆 GitHub 仓库就直接在仓库根目录开始。Git 历史可用 `git log --oneline` 查看。
本规范化版本默认使用独立的 Compose 项目和卷（cloud-clinic-normalized），端口 8089；未迁移旧卷。不要覆盖旧版 .env、指向旧卷或删除已有数据。手动启动请另建独立空库。
## 方法一：已有 Docker Desktop 时
1. 确保 Docker Desktop 已启动并使用 Linux 容器。在 Windows Terminal 的 PowerShell 运行 `docker compose version`。
2. 在仓库根目录执行以下代码，仅当 **尚不存在** `.env` 才生成配置。它会生成互不相同的本机随机密码，控制台只显示演示用户口令。不要将这些口令发到群里或提交 Git。
```powershell
if (Test-Path .env) { throw '.env 已存在，请使用或编辑原文件，不要覆盖' }
function New-LocalSecret { [Guid]::NewGuid().ToString('N') }
$demo = New-LocalSecret
@("CLINIC_DB_PASSWORD=$(New-LocalSecret)", "CLINIC_ROOT_PASSWORD=$(New-LocalSecret)", "CLINIC_DEMO_PASSWORD=$demo", "CLINIC_WEB_PORT=8089") | Set-Content -Encoding ascii .env
Write-Host "本机演示登录口令：$demo"
docker compose up --build -d
docker compose ps
```
3. 打开 **http://localhost:8089**。第一次需要下载镜像与依赖。出现无号源/连接错误时，先看 `docker compose logs --tail 60 backend mysql`，待后端完成启动后刷新页面。数据库和后端没有映射到宿主机公网端口，网页默认只绑定本机。若 8089 被占用，修改 `.env` 的 `CLINIC_WEB_PORT` 再 `docker compose up -d`。
4. 退出用 `docker compose stop`，下次 `docker compose start`。**不需要删除 volume**。已有卷保留资料和首次数据库凭据，随意改 DB 密码会让应用无法连接。
## 方法二：不用 Docker
需要 JDK 17、Maven 3.9、Node 22（含 npm）、MySQL 8。先用 `java -version`、`mvn -version`、`node -v`、`mysql --version` 检查。
1. 在 MySQL 客户端，用有权限的管理员账号创建**空的**本机库及演示应用账号。将示例中的中文占位替换为自己生成的长随机口令：
```sql
CREATE DATABASE cloud_clinic_norm CHARACTER SET utf8mb4;
CREATE USER 'clinic_norm'@'localhost' IDENTIFIED BY '替换为本机数据库演示口令';
GRANT SELECT, INSERT, UPDATE, DELETE ON cloud_clinic_norm.* TO 'clinic_norm'@'localhost';
```
2. 在**项目根目录**的新 PowerShell（不是 MySQL 提示符）初始化结构与相对日期模拟数据：
```powershell
mysql --default-character-set=utf8mb4 -u root -p cloud_clinic_norm -e "source database/schema.sql"
mysql --default-character-set=utf8mb4 -u root -p cloud_clinic_norm -e "source database/seed.sql"
```
只对新库执行一次；不要重复导入。若 MySQL 管理员账号不叫 root，替换该用户名。
3. 后端窗口：
```powershell
$env:CLINIC_DB_URL='jdbc:mysql://localhost:3306/cloud_clinic_norm?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true'
$env:CLINIC_DB_USER='clinic_norm'
$env:CLINIC_DB_PASSWORD=Read-Host '输入刚设置的本机数据库演示口令'
$env:CLINIC_DEMO_PASSWORD=Read-Host '输入不少于10位的虚构账号演示口令'
cd backend
mvn spring-boot:run
```
4. 前端窗口，从项目根目录运行：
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
