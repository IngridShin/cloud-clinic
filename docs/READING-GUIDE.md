# 从预约按钮读到数据库：门诊 Demo 源码导读

第一次读项目，不用按目录从上到下读。先用虚构账号走一遍一个场景，再拿着同一预约的编号读代码。以下 Java 源码链接均指向当前注释版。

## 先分清四个编号

患者选中的是 **时段号 slotId**（哪一次放号）。预约确认后拿到 **预约号 appointmentId**（哪一笔线上预约）。收费岗登记才建立 **就诊号 visitId**（本次门诊）。一次就诊可开多张 **单据 orderId**，检查报告或发药结果归到某张单，不直接挂在预约号下。没有开单也可以正常结诊。

## 读法一：点「确认预约」为什么只占一个名额？

| 层次 | 打开哪个文件、找什么 | 读完应该能回答 |
|---|---|---|
| 页面 | [ClinicView.vue](../frontend/src/views/ClinicView.vue) 的 `book` | 页面提交就诊人和时段，为什么不提交显示的余号？ |
| 网络 | [http.ts](../frontend/src/api/http.ts) 的 `operation`、`replay` | 请求前先保存操作键，断网后为什么不能改用新键？ |
| 接口 | [BookingApi.java](../backend/src/main/java/clinic/booking/BookingApi.java) 的 `book` | 服务器如何识别操作者？谁是真正的就诊人？ |
| 事务 | [Operations.java](../backend/src/main/java/clinic/booking/Operations.java) 的 `execute`，再看 [Bookings.java](../backend/src/main/java/clinic/booking/Bookings.java) 的 `book` | 回执和实际写入如何保持一致？两个请求争最后一号时哪一步会让它们排队？ |
| 数据库 | [Slots.java](../backend/src/main/java/clinic/schedule/Slots.java) 的 `AVAILABLE`，以及 [schema.sql](../database/schema.sql) 的 `appointment`、`slot_hold`、`operation_log` | 为什么 3 个名额、1 笔有效预约和 1 个未到期暂锁，还能约 1 个？ |

看到“客户端连接中断”别急着按第二次预约。服务端可能已经提交，只是回执没送到。这里的**幂等**就是：同一账号、同一操作键、同一内容重试，只取回同一次业务结果。它与**事务**不同：事务保证应该一起发生的多步写入一起成功或一起回滚。

## 读法二：为什么改约不用先退号？

对照 [HoldPanel.vue](../frontend/src/views/HoldPanel.vue) 的 `start`、`swap`、`leave` 和 [Holds.java](../backend/src/main/java/clinic/booking/Holds.java) 的 `create`、`confirm`、`abandon`。假设从星期一改到星期三：建锁时仍拿着星期一的号，星期三的名额暂时保留；只有确认成功才换号。超时或放弃时释放的是**星期三的暂锁**，不是星期一的预约。页面显示的倒计时用于提示，是否过期由服务端时钟决定。

## 读法三：沿着一张检查单走一圈

在 [OutpatientDesk.vue](../frontend/src/views/OutpatientDesk.vue) 依次找 `register`、`markPaid`、`saveChart`、`issue`、`fulfill`、`review` 和 `closeVisit`。路由在 [OutpatientApi.java](../backend/src/main/java/clinic/outpatient/OutpatientApi.java)，业务在 [Outpatient.java](../backend/src/main/java/clinic/outpatient/Outpatient.java)。

- **窗口登记**：`register` 锁住原预约，核对就诊人，生成或找回同一个就诊号。若正在改约，不能一边占着新号一边用旧号登记。
- **收费与接诊**：模拟收费落在 `op_charge`，单位为分。医生只看到已收费、且属于本人排班的就诊，不是“账号只要叫医生就能看所有人”。
- **执行与已阅**：医生开立 `op_order`，对应岗位把结果写进 `op_fulfillment`。执行岗提交报告不等于医生已经看过；有未阅检查/检验结果时，尝试结诊应被拒绝。没有开单时，不强制去检查或药房。
- **怎么验证**：[tests/outpatient.py](../tests/outpatient.py) 有并发重复收费、错岗拒绝、已登记禁止退改等断言；[tests/outpatient-browser.py](../tests/outpatient-browser.py) 走的是实际页面而非直接改数据库。

## 读法四：AI 为什么不能直接替患者挂号？

从 [SemanticPanel.vue](../frontend/src/views/SemanticPanel.vue) 找 `suggest`，接着看 [SemanticTriage.java](../backend/src/main/java/clinic/triage/SemanticTriage.java) 和 [RuleCatalog.java](../backend/src/main/java/clinic/triage/RuleCatalog.java)。模型只把一段虚构描述归入允许的标签；科室、接诊范围和理由来自当前已发布的规则。分数低、标签无效或模型超时就让人手动选择。分数是匹配强度，不是诊断概率。用户确认科室后仍须另选时段、确认预约。

## 读法五：转住院不等于已入院

在 [TransferDesk.vue](../frontend/src/views/TransferDesk.vue) 跟一次「申请 → 登记 → 回查」，再看 [Admissions.java](../backend/src/main/java/clinic/outpatient/Admissions.java)。每份申请绑定一次门诊，每条入院记录绑定一份申请。前端不能指定“我有哪个院区权限”，服务端按登录账号与原就诊的排班查权限。没有住院号表示待登记，有住院号才表示已入院。门诊结诊不删除申请。

检验面板和已签发处方的逐项核验见 [OrderDetails.java](../backend/src/main/java/clinic/outpatient/OrderDetails.java)；金额聚合见 [Reconciliation.java](../backend/src/main/java/clinic/outpatient/Reconciliation.java)；拒绝操作回滚后另记审计的原因见 [ClinicalLog.java](../backend/src/main/java/clinic/outpatient/ClinicalLog.java)。表与业务编号对应见 [完整操作卡](COMPLETE.md)。
