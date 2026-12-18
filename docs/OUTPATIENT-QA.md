> **历史门诊版记录（旧验收编号）。** 最新操作和验收以 [完整操作卡](COMPLETE.md)、[完整验收记录](COMPLETE-QA.md) 为准。

# 院内门诊版：测试记录与复验入口

本页记录本工程在隔离环境里的技术验证，不代替课程验收。所有患者、账号、医嘱和执行结果均为虚构示例。收费仅登记模拟金额。各轮测试独立新建 MySQL，不使用任何业务库。

## 实测结果

| 范围 | 用什么验证 | 观察结果 |
|---|---|---|
| A19 / F14 挂号收费 | 真实 API + MySQL；界面从患者原预约入口开始 | 核对就诊人和有效预约；并发重复登记/收费各只落一笔；未收费不进入医生队列 |
| A20 / F15–17 接诊、检查、检验 | 真实 API；另用 390×844 的 Chromium 登录不同岗位 | 医生只见本人排班。检查、检验分单回写同一就诊；错误岗不能代交；同内容重试不重复，不同内容不能覆盖。未完成单据或未阅结果不能结诊 |
| A21 / F18–19 处置、药房 | 真实 API + MySQL；浏览器完整回查 | 独立按医生已签发处置单/处方登记执行，不能无单发药。四张单据与四份执行记录关联同一就诊；另测无单分支可以结诊 |
| A22 / BR-09–11 反例与状态约束 | 实际后端/数据库；包括并发 | 已取消/被改约的原预约不可登记；活动暂锁先处理；到院后拒绝普通退改。登记/退号竞争仅有一个成功。普通账号、工作人员及其他非对应岗位不可跨权写入 |
| UC07 完整屏幕流程 | 生产构建 Vue + Chromium 158 + Java 后端 + MySQL 8.4.13 | 患者预约后六岗依次独立登录；结束后刷新，用原就诊号再查回四条单据和结果。患者原报到卡不再出现退改按钮；该 390 像素宽度下未出现横向滚动或未捕获 JS 错误 |
| 原 A01–A16 / N01–N05 | 原有功能、故障恢复、并发和手机浏览器脚本均重跑 | 原预约、授权代办、候补、改约、配置等覆盖保持通过。现在共有 28 个基础表（原23＋新增5）与原 resolved_grant 视图 |
| 原 A17 / A18 | A17 为真实本地 Ollama/Qwen 与浏览器；A18 独立使用受控故障源及浏览器 | A17 本轮冷请求 3026 ms，按 3 秒预算回退；单独预热 13695 ms 后，真实推理 2259 ms 返回「复诊」/全科门诊，需本人确认。A18 九种故障均可手工查号并保持预约和余号不变 |
| 构建与原 NF01 | Java 17 Maven，Node 22 Vite 6.4.1；真实库重新装载 100 医生 / 10000 时段 | 8 项原 JUnit 无失败，前端生产构建通过。原排班查询 20 并发，200/200 请求正确且 2s 内完成，p95 0.617s；不是门诊或 AI 的压测指标 |
| 部署配置 | Compose 2.39.4 分别解析启用/关闭 AI 的配置；PowerShell 7.4.13 及 Bash 验证启动路径 | 绑定 127.0.0.1:8091，使用新项目的独立数据卷；两种脚本仅在真实 AI 模式尝试下载、校验和预热模型；命令分支验证用了测试替身，不是实机容器启动 |

[脱敏运行摘要](evidence/outpatient/verified-runs.txt) ｜ [实际移动宽页面：医生结诊后回查同一就诊](evidence/outpatient/closed-visit.png)。截图来自浏览器读取真实测试服务，不是手绘设计稿。

## 怎么复验

从项目根目录构建：`mvn -f backend/pom.xml package`；再在 `frontend` 执行 `npm ci`、`npm run build`。用普通用户准备 Java 17、MySQL 8 服务端和客户端、Node 22、Python 3；浏览器脚本另需 Python Playwright 与 Chromium。若工具没在 PATH，按 [AI 配置](SEMANTIC.md) 设置 JAVA、MYSQLD、MYSQL、MYSQL_BASEDIR、NODE、QA_CHROMIUM。不要指向现有业务库。下列命令在 Bash 下运行，每条命令另起一套临时测试库：

```bash
# 新业务用例：数据库＋HTTP 行为、重复提交、越权、并发
CLINIC_AI_ENABLED=false CLINIC_EXTRA_TEST="$PWD/tests/outpatient.py" bash tests/local-mysql.sh
# 原患者入口＋新六岗真实页面；Vite preview 提供上一段新构建的静态文件
CLINIC_AI_ENABLED=false CLINIC_EXTRA_TEST="$PWD/tests/outpatient-browser.py" bash tests/local-mysql.sh
# 原业务 / 数据规范化 / 移动页面回归
CLINIC_FULL_TEST=1 CLINIC_BROWSER_TEST=1 bash tests/local-mysql.sh
```

真实模型与受控故障必须区分：A17/A18 的重跑方式见 [SEMANTIC.md](SEMANTIC.md)。测试环境实测不代表已在所有 Windows/macOS 或 Docker Desktop 上实机启动；未验证真实院方授权、生产临床或支付接入。初次启动镜像仍需联网，真实模型还需要单独准备权重；普通六岗演示不需要它们的推理结果。
