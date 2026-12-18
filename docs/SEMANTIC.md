# AI 辅助选科：接口与演示复现

范围是需求 V1.3 F03/UC01、概要 V2.4 §3.3、A17/A18。既有 F01–F13 中的其它功能不扩充。此功能是对虚构文字作**目录导航**，不是挂号决策、诊断、急症分诊、治疗或真实病历处理。

## 谁负责什么

1. Vue 的「AI 辅助选科」独立于「用演示标签辅助选科」。客户端只发送 text，不附登录令牌或就诊人；原文不写 localStorage / sessionStorage。不应输入任何身份或真实病历。用户仍能直接进入目录。
2. **POST /api/v1/triage/semantic** 接受且仅接受 JSON 的 `text` 字符串（非空、1–500 个 Unicode 码点）；错误字段、空白、超长或类型错误返回 HTTP 400。匿名可用，不写入业务库。原 `POST /api/v1/triage` 仍是字面标签匹配，不依赖 Ollama。
3. Spring 读取已发布规则且所属科室仍启用的标签；本地 Ollama 仅得到虚构描述和这份标签清单。限定 JSON 结构：单一标签（空字符串代表拒绝）和整数强度 0–100。归一化得分与配置阈值比较；不是校准概率。关闭流式输出，限制上下文、返回长度及并行数。文本和模型生成体不记入普通应用日志，不上传第三方服务。
4. 有明确的并列目的结构时，入口先提示拆开或手选；这是拒绝推荐的保护条件，不会生成任何正向标签。提示词区分近义标签的目录含义。模型不得生成最终科室、候诊时间或医疗建议。后端再次按**精确标签**查询最新发布版本与启用科室，理由来自规则、接诊范围来自目录。只有用户点击「确认科室并查号」才采用候选；不会选中时段、创建预约、暂锁或消耗名额。原页面初始化会照常显示用户之前选中的人工筛选结果，不能把它当作 AI 自动选科。
5. 返回外层 `{requestId,code,data}`。成功 `data.status=MATCH`，`items` 包含 departmentId、name、scope、matched、reasons，`version` 为规则版本，score 仅用于复核；失败 `status=FALLBACK,items=[],version=""`，有可读 fallback 及 reasonCode。低分、无匹配、无效/失效标签、模型不可用、错误结构、模型摘要变化、超时、繁忙等均不返回猜测候选。用户仍能手选、原标签匹配或联系服务台。模型自评再高也不能覆盖无效标签。
6. 模型是 [Qwen3-4B-Instruct-2507](https://huggingface.co/Qwen/Qwen3-4B-Instruct-2507)，Ollama 的 [qwen3:4b-instruct](https://ollama.com/library/qwen3:4b-instruct) Q4_K_M。运行时先向同一本地服务核对清单 SHA-256 `0edcdef34593eac1aa2be9c7d06c432dcf81945adca5eca2f27662c18f168ba0`，再推理。模板版本 `labels-v2`；Ollama 已验证版本 0.13.5。按 [Ollama 结构化输出](https://docs.ollama.com/capabilities/structured-outputs) 约束格式，仍需服务端检查内容。

## 怎么部署

Windows 推荐项目根目录 `.\Start-Clinic.ps1`：内部用独立的本地 Compose 服务 `ollama`，无宿主模型端口，不需云 Key。首次启动从官方 registry 拉模型（约 2.5 GB，另需镜像/构建依赖空间），核验摘要后，启动前用同一个服务端适配器、当前启用标签以及与 A17 不同的中性虚构句预热。预热 CLI 直接只读查询目录，不经过新的业务入口，不创建预约；启动准备最多 60 秒，与患者的 3 秒预算分开。首次准备阶段不纳入 3 秒请求指标。再次启动建议仍用启动脚本，让它确认已有模型并预热。手动部署可在已安装本地 Ollama 的机器执行 `ollama pull qwen3:4b-instruct`，用下文的 Java 预热命令（已配置与后端相同的数据库连接环境）准备应用提示；裸机后端通过 http://127.0.0.1:11434 调本机服务。模型或规则更新应重新做阈值验证，不要把其他模型冒充受测版本。无需也不应配置商业 API Key。

Linux / macOS Docker 手动路径：
```sh
# 复制 .env.example 到 .env，分别设置三个本机随机口令。
docker compose --profile ai up --build -d
docker compose exec -T ollama ollama pull qwen3:4b-instruct
docker compose exec -T backend java -Dloader.main=clinic.triage.Prewarm -cp /app/app.jar org.springframework.boot.loader.launch.PropertiesLauncher
```
裸机：在 backend 目录执行 `mvn package` 后，运行 `java -Dloader.main=clinic.triage.Prewarm -cp target/cloud-clinic-1.0.0.jar org.springframework.boot.loader.launch.PropertiesLauncher`。模型长时间闲置（10 分钟）或更新已发布标签后，可再次运行。仅给模型随意发一句话不一定能在慢 CPU 上预热应用的完整提示。

页面默认 http://localhost:8090。初次启动必须能获取依赖，离线验收前预备并验证好镜像、构建与模型卷。不把模型文件提交进 Git；同一台机器正常 stop/start 可复用。

- `CLINIC_AI_TIMEOUT_MS=3000`（默认）：本地模型身份检查及完整推理共用超时预算；不是原 NF01 排班查询的 2 秒目标。冷启动/不同 CPU/并发可能导致回退。模型忙时不排队拖慢人工流程。
- `CLINIC_AI_THRESHOLD=0.90`（已锁定的课程演示配置）：0.80 是原试跑值，调参实测后改为 0.90；理由见验收记录。非医疗评价阈值，不对外承诺准确率。阈值 0 与延长超时仅在专用评估进程采集分数，不能当默认验收结果。
- `CLINIC_AI_ENABLED=false` 或入口脚本 `-NoAI`：不请求模型，继续手动。模型缺失/未启动时亦回退。Docker 内 `CLINIC_OLLAMA_URL=http://ollama:11434`，不能写成容器自己的 localhost；裸机则使用回环。后端拒绝外网 URL、认证信息、重定向。

## 怎么复验

1. 在隔离环境准备项目原有 Python Playwright、Chromium、MySQL 8、Java 17、已构建 JAR 和前端 `npm ci`。将 JAVA、MYSQLD、MYSQL、MYSQL_BASEDIR、NODE、QA_CHROMIUM 指向本机相应可执行文件/根目录（PATH 中已有则可省）。`tests/local-mysql.sh` 创建并移除自己的测试 DB，不接受业务库。
2. A18：`CLINIC_OLLAMA_URL=http://127.0.0.1:12471 CLINIC_AI_VERIFY=faults CLINIC_EXTRA_TEST="$PWD/tests/ai/flows.py" bash tests/local-mysql.sh`。Python 测试桩仅监听指定回环测试端口，制造超时、503、低分、无匹配、未发布标签、推理期间停用科室、模型摘要不符／缺失、模型未安装；用真实浏览器手工路径确认仍能查号并用 SQL 对照。不能把此过程当 A17 真推理。
3. A17：确保**真实** Ollama 已安装受测模型并预热，`CLINIC_OLLAMA_URL=http://127.0.0.1:11434 CLINIC_AI_VERIFY=real CLINIC_EXTRA_TEST="$PWD/tests/ai/flows.py" bash tests/local-mysql.sh`。用相同虚构文本对比两入口，浏览器点击确认前不应因推荐再发查号请求，确认后观察相应号源，SQL 对照预约／名额／暂锁状态。
4. 阈值评估：同一模型和固定提示词，`tests/ai/synthetic-cases.json` 显式区分 40 条调参和 20 条留出，无实际患者数据。边界预期是维护者给出的课程示例，不属于临床标注或同学实测。评估时用 `CLINIC_AI_THRESHOLD=0 CLINIC_AI_TIMEOUT_MS=20000` 捕获分值；设置 `CLINIC_EVAL_THRESHOLD`、`CLINIC_AI_EVIDENCE`（保存结果的目录）、`CLINIC_PROFILE_SPLIT=tune`，把 `tests/ai/profile.py` 作为 CLINIC_EXTRA_TEST。记录冷/热，比较固定档位；确定阈值才以 holdout 重跑，不能根据留出集再宣称“独立复测”。默认接口复测同一 20 条：单独启动测试进程，设置 `CLINIC_PROFILE_SPLIT=holdout CLINIC_EVAL_THRESHOLD=0.90 CLINIC_AI_THRESHOLD=0.90 CLINIC_AI_TIMEOUT_MS=3000`，并换一个空的 `CLINIC_AI_EVIDENCE` 输出目录；不要覆盖 20 秒的测量结果。实际应用仍按配置的 3 秒及验收阈值跑 A17/A18。
5. 原回归：`CLINIC_FULL_TEST=1 CLINIC_BROWSER_TEST=1 bash tests/local-mysql.sh`。未进行 Windows 或 Docker Desktop 实机验收时，不标注为已通过。
