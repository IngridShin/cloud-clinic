# 云脑诊疗平台 · Cloud Clinic
单院多院区「智能导诊与预约挂号」课程实训，采用虚构账号与排班；不接入真实诊疗、实名库、支付或短信。
## 开发基线
需求 V1.1、概要设计 V2.1。Spring Boot 3 / Java 17、MySQL 8 InnoDB、Vue 3 / Node 22。金额单位为分；数据库统一 UTC，院区展示 Asia/Shanghai。
## 本地开发
1. 在**空的演示数据库**依次导入 `database/schema.sql` 与 `database/seed.sql`。种子排班为初始化当日起两天后；演示一段时间后可由后台新排班，而不是重建正在使用的数据库。
2. 后端设置 `CLINIC_DB_URL`、`CLINIC_DB_USER`、`CLINIC_DB_PASSWORD`、`CLINIC_DEMO_PASSWORD`（自定不少于10字符的演示口令），执行 `cd backend && mvn spring-boot:run`。默认仅监听 127.0.0.1:8080。
3. 新终端：`cd frontend && npm ci && npm run dev`，打开 Vite 打印的本机网址。默认查询未来 8 天。账号 `demo01` 为本人，`demo02` 可演示代办，`staff` 为工作人员，均为虚构身份；勿使用个人密码作为演示口令。
4. 首次走查：选择科室/日期 → 选择有余号时段 → 登录并核对实际就诊人、报到地点和截止时间 → 确认预约 → 我的预约 / 报到卡 → 确认退号 → 返回列表，名额恢复。
## 验证
`cd backend && mvn -B package`。在具备 MySQL 8 服务端及客户端的 Linux/macOS 环境执行 `bash tests/local-mysql.sh`；脚本在独立临时目录启动测试数据库，**不会连接到已有业务库**。默认使用端口 33317/18080；可配置 `MYSQLD`、`MYSQL`、`MYSQL_BASEDIR` 和 `JAVA`。
本机知识库、原始问卷和含个人信息的课程文档不纳入本仓库。测试仅对课程模拟范围负责。
