-- MySQL 8; configure connection time zone UTC. Install into an EMPTY DB.
SET NAMES utf8mb4;
-- 身份模型：account 表示登录主体，patient 表示实际就诊人。操作者可以替别人预约，两种编号不能混用。
CREATE TABLE account (id VARCHAR(48) PRIMARY KEY,username VARCHAR(80) NOT NULL UNIQUE,password_hash VARCHAR(100) NOT NULL,role VARCHAR(16) NOT NULL,masked_name VARCHAR(40) NOT NULL);
CREATE TABLE patient (id VARCHAR(48) PRIMARY KEY,account_id VARCHAR(48) NOT NULL UNIQUE,FOREIGN KEY(account_id) REFERENCES account(id));
CREATE TABLE login_session (digest CHAR(64) PRIMARY KEY,account_id VARCHAR(48) NOT NULL,expires_at DATETIME(6) NOT NULL,FOREIGN KEY(account_id) REFERENCES account(id),INDEX(expires_at));
-- 申请和授权不能合并。申请保存“想要什么”，access_grant 保存“最终批准什么”；审批时可缩小范围。
CREATE TABLE grant_request (id VARCHAR(48) PRIMARY KEY,proxy_id VARCHAR(48) NOT NULL,patient_id VARCHAR(48) NOT NULL,expires_at DATETIME(6) NOT NULL,status VARCHAR(16) NOT NULL DEFAULT 'PENDING',FOREIGN KEY(proxy_id) REFERENCES account(id),FOREIGN KEY(patient_id) REFERENCES patient(id),INDEX(patient_id,status));
-- 每行一个操作权限，例如 READ。复合主键避免同一申请重复记录同一权限，无需拆逗号字符串。
CREATE TABLE grant_request_scope (request_id VARCHAR(48) NOT NULL,scope_code VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL CHECK (scope_code IN ('READ','BOOK','SUBSCRIBE','CANCEL','RESCHEDULE')),PRIMARY KEY(request_id,scope_code),FOREIGN KEY(request_id) REFERENCES grant_request(id) ON DELETE CASCADE);
CREATE TABLE access_grant (id VARCHAR(48) PRIMARY KEY,request_id VARCHAR(48) UNIQUE,direct_proxy_id VARCHAR(48),direct_patient_id VARCHAR(48),expires_at DATETIME(6) NOT NULL,status VARCHAR(16) NOT NULL,FOREIGN KEY(request_id) REFERENCES grant_request(id),FOREIGN KEY(direct_proxy_id) REFERENCES account(id),FOREIGN KEY(direct_patient_id) REFERENCES patient(id),CHECK ((request_id IS NOT NULL AND direct_proxy_id IS NULL AND direct_patient_id IS NULL) OR (request_id IS NULL AND direct_proxy_id IS NOT NULL AND direct_patient_id IS NOT NULL)),INDEX(direct_proxy_id,direct_patient_id,status));
CREATE TABLE access_grant_scope (grant_id VARCHAR(48) NOT NULL,scope_code VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL CHECK (scope_code IN ('READ','BOOK','SUBSCRIBE','CANCEL','RESCHEDULE')),PRIMARY KEY(grant_id,scope_code),FOREIGN KEY(grant_id) REFERENCES access_grant(id) ON DELETE CASCADE);
-- Request approval takes its immutable parties from the original request; a direct grant owns its parties.
-- resolved_grant 是视图，不复制授权人/就诊人；来自原申请或直接授权的记录，用同一对编号做校验。
CREATE ALGORITHM=MERGE SQL SECURITY INVOKER VIEW resolved_grant AS
SELECT g.id,g.request_id,COALESCE(g.direct_proxy_id,r.proxy_id) AS proxy_id,COALESCE(g.direct_patient_id,r.patient_id) AS patient_id,g.expires_at,g.status
FROM access_grant g LEFT JOIN grant_request r ON r.id=g.request_id;
-- 此表仅保存常用联系人；每次办理仍需另查未撤销、未过期且含本次操作的授权。
CREATE TABLE saved_patient (account_id VARCHAR(48) NOT NULL,patient_id VARCHAR(48) NOT NULL,PRIMARY KEY(account_id,patient_id),FOREIGN KEY(account_id) REFERENCES account(id),FOREIGN KEY(patient_id) REFERENCES patient(id));
CREATE TABLE department (id VARCHAR(48) PRIMARY KEY,name VARCHAR(80) NOT NULL,scope VARCHAR(400),limits_text VARCHAR(400),status VARCHAR(16) NOT NULL,version INT NOT NULL DEFAULT 1);
CREATE TABLE campus (id VARCHAR(48) PRIMARY KEY,name VARCHAR(80) NOT NULL);
-- 报到指引按科室和院区共同确定；排班若另有 guide_override，则展示时优先使用排班指引。
CREATE TABLE dept_guide (department_id VARCHAR(48) NOT NULL,campus_id VARCHAR(48) NOT NULL,guide VARCHAR(700),PRIMARY KEY(department_id,campus_id),FOREIGN KEY(department_id) REFERENCES department(id),FOREIGN KEY(campus_id) REFERENCES campus(id));
CREATE TABLE doctor (id VARCHAR(48) PRIMARY KEY,department_id VARCHAR(48) NOT NULL,name VARCHAR(80) NOT NULL,scope VARCHAR(400),version INT NOT NULL DEFAULT 1,FOREIGN KEY(department_id) REFERENCES department(id));
CREATE TABLE triage_rule (id VARCHAR(48) NOT NULL,version INT NOT NULL,department_id VARCHAR(48) NOT NULL,reason VARCHAR(500) NOT NULL,status VARCHAR(16) NOT NULL,PRIMARY KEY(id,version),FOREIGN KEY(department_id) REFERENCES department(id));
-- 标签属于规则的一个版本，而不是永久属于该规则；联查必须同时匹配规则编号和版本号。
CREATE TABLE triage_rule_tag (rule_id VARCHAR(48) NOT NULL,version INT NOT NULL,tag VARCHAR(80) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,display_order TINYINT UNSIGNED NOT NULL CHECK (display_order BETWEEN 1 AND 20),PRIMARY KEY(rule_id,version,tag),UNIQUE(rule_id,version,display_order),FOREIGN KEY(rule_id,version) REFERENCES triage_rule(id,version) ON DELETE CASCADE);
-- schedule 表示医生在某天某院区的排班，slot 是排班内可分别预约的时段，开始/结束与容量按时段管理。
CREATE TABLE schedule (id VARCHAR(48) PRIMARY KEY,doctor_id VARCHAR(48) NOT NULL,campus_id VARCHAR(48) NOT NULL,local_day DATE NOT NULL,status VARCHAR(16) NOT NULL,cancel_cutoff DATETIME(6) NOT NULL,reschedule_cutoff DATETIME(6) NOT NULL,guide_override VARCHAR(700),version INT NOT NULL DEFAULT 1,FOREIGN KEY(doctor_id) REFERENCES doctor(id),FOREIGN KEY(campus_id) REFERENCES campus(id));
CREATE TABLE slot (id VARCHAR(48) PRIMARY KEY,schedule_id VARCHAR(48) NOT NULL,starts_at DATETIME(6) NOT NULL,ends_at DATETIME(6) NOT NULL,capacity INT NOT NULL,fee INT NOT NULL,FOREIGN KEY(schedule_id) REFERENCES schedule(id),CHECK(capacity>0 AND fee>=0 AND ends_at>starts_at),INDEX(starts_at),INDEX(schedule_id,starts_at));
-- 仅 ACTIVE 预约产生 live_patient；MySQL 唯一键允许多个 NULL，所以退号历史可以保留，同人同一时段只能有一个有效号。
CREATE TABLE appointment (id VARCHAR(48) PRIMARY KEY,patient_id VARCHAR(48) NOT NULL,actor_id VARCHAR(48) NOT NULL,slot_id VARCHAR(48) NOT NULL,status VARCHAR(16) NOT NULL,source_id VARCHAR(48) UNIQUE,created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),live_patient VARCHAR(48) GENERATED ALWAYS AS (IF(status='ACTIVE',patient_id,NULL)) STORED,UNIQUE KEY uq_live_patient(slot_id,live_patient),FOREIGN KEY(patient_id) REFERENCES patient(id),FOREIGN KEY(actor_id) REFERENCES account(id),FOREIGN KEY(slot_id) REFERENCES slot(id),FOREIGN KEY(source_id) REFERENCES appointment(id),INDEX(patient_id,created_at));
-- 暂锁占用的是目标时段，原预约仍有效。pending_appointment 的唯一约束限制每笔原预约同时仅有一条待处理锁。
CREATE TABLE slot_hold (id VARCHAR(48) PRIMARY KEY,appointment_id VARCHAR(48) NOT NULL,actor_id VARCHAR(48) NOT NULL,target_slot_id VARCHAR(48) NOT NULL,expires_at DATETIME(6) NOT NULL,status VARCHAR(16) NOT NULL,pending_appointment VARCHAR(48) GENERATED ALWAYS AS (IF(status='PENDING',appointment_id,NULL)) STORED UNIQUE,FOREIGN KEY(appointment_id) REFERENCES appointment(id),FOREIGN KEY(actor_id) REFERENCES account(id),FOREIGN KEY(target_slot_id) REFERENCES slot(id),INDEX(target_slot_id,status,expires_at),INDEX(status,expires_at));
-- 同一账号、同一操作键是一笔意图的标识；fingerprint 识别同键换内容，result_json 用来回放原回执。
CREATE TABLE operation_log (actor_id VARCHAR(48) NOT NULL,op_key VARCHAR(80) NOT NULL,fingerprint CHAR(64) NOT NULL,op_kind VARCHAR(12) NOT NULL,status VARCHAR(16) NOT NULL,http_status INT,result_json JSON,PRIMARY KEY(actor_id,op_key),FOREIGN KEY(actor_id) REFERENCES account(id));
-- 截止业务日按北京时间计，次日零时等于该日 UTC 16:00；expires_at 是计算列，应用不能另写一份。
CREATE TABLE subscription (id VARCHAR(48) PRIMARY KEY,actor_id VARCHAR(48) NOT NULL,patient_id VARCHAR(48) NOT NULL,department_id VARCHAR(48) NOT NULL,doctor_id VARCHAR(48),day_from DATE NOT NULL,day_to DATE NOT NULL,period VARCHAR(16) NOT NULL,expires_at DATETIME(6) GENERATED ALWAYS AS (TIMESTAMP(day_to,'16:00:00')) VIRTUAL,status VARCHAR(16) NOT NULL,grant_id VARCHAR(48),created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),FOREIGN KEY(grant_id) REFERENCES access_grant(id),FOREIGN KEY(actor_id) REFERENCES account(id),FOREIGN KEY(patient_id) REFERENCES patient(id),FOREIGN KEY(department_id) REFERENCES department(id),FOREIGN KEY(doctor_id) REFERENCES doctor(id),INDEX(department_id,status),INDEX(patient_id,status));
-- 先记录事件，再异步产生用户消息。同一事件可通知两个不同账号，但同一接收人不会收到两份。
CREATE TABLE outbox_event (id VARCHAR(48) PRIMARY KEY,event_type VARCHAR(20) NOT NULL,ref_id VARCHAR(48) NOT NULL,slot_id VARCHAR(48) NOT NULL,actor_id VARCHAR(48),patient_id VARCHAR(48),done BOOLEAN NOT NULL DEFAULT FALSE,attempts INT NOT NULL DEFAULT 0,last_error VARCHAR(80),created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),retry_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),UNIQUE(event_type,ref_id),INDEX(done,retry_at));
CREATE TABLE inbox_message (id VARCHAR(48) PRIMARY KEY,event_id VARCHAR(48) NOT NULL,recipient_id VARCHAR(48) NOT NULL,is_read BOOLEAN NOT NULL DEFAULT FALSE,created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),UNIQUE(event_id,recipient_id),FOREIGN KEY(event_id) REFERENCES outbox_event(id),FOREIGN KEY(recipient_id) REFERENCES account(id),INDEX(recipient_id,created_at));
CREATE TABLE admin_audit (id BIGINT PRIMARY KEY AUTO_INCREMENT,actor_id VARCHAR(48) NOT NULL,action_name VARCHAR(60) NOT NULL,ref_id VARCHAR(48) NOT NULL,version INT NOT NULL,created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),FOREIGN KEY(actor_id) REFERENCES account(id));
-- F14-F19: a visit is not an appointment; source appointment/person/slot are immutable.
-- 把医生登录账号与出诊医生相连：院内访问使用登录账号校验，预约排班则使用医生编号。
CREATE TABLE op_doctor_account (
  account_id VARCHAR(48) PRIMARY KEY, doctor_id VARCHAR(48) NOT NULL UNIQUE,
  FOREIGN KEY(account_id) REFERENCES account(id), FOREIGN KEY(doctor_id) REFERENCES doctor(id)
);
-- 预约一旦登记生成唯一就诊编号。appointment_id 唯一，防止窗口重复操作又建一趟就诊。
CREATE TABLE op_visit (
  id VARCHAR(48) PRIMARY KEY, appointment_id VARCHAR(48) NOT NULL UNIQUE,
  registered_by VARCHAR(48) NOT NULL, registered_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  -- §5.3：保存登记时的价格快照，登记后目录价变化不能改动本次应收金额。
  registration_fee_cents INT NOT NULL CHECK(registration_fee_cents>=0),
  chart VARCHAR(1000), chart_by VARCHAR(48), chart_at DATETIME(6),
  closed_by VARCHAR(48), closed_at DATETIME(6),
  FOREIGN KEY(appointment_id) REFERENCES appointment(id), FOREIGN KEY(registered_by) REFERENCES account(id),
  FOREIGN KEY(chart_by) REFERENCES account(id), FOREIGN KEY(closed_by) REFERENCES account(id),
  CHECK ((chart IS NULL AND chart_by IS NULL AND chart_at IS NULL) OR (chart IS NOT NULL AND chart_by IS NOT NULL AND chart_at IS NOT NULL)),
  CHECK ((closed_by IS NULL AND closed_at IS NULL) OR (closed_by IS NOT NULL AND closed_at IS NOT NULL AND chart IS NOT NULL))
);
-- 一份就诊最多一笔模拟挂号费。amount_cents 的单位是分；与多张单据联查时不要把同一收费按单数累加。
CREATE TABLE op_charge (
  id VARCHAR(48) PRIMARY KEY, visit_id VARCHAR(48) NOT NULL UNIQUE, amount_cents INT NOT NULL CHECK(amount_cents>=0),
  recorded_by VARCHAR(48) NOT NULL, recorded_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  FOREIGN KEY(visit_id) REFERENCES op_visit(id), FOREIGN KEY(recorded_by) REFERENCES account(id)
);
-- 检查、检验、处置、处方共用单据表，靠 kind 区分；(visit_id,intent_key) 防止同一次开单重试产生两张单。
CREATE TABLE op_order (
  id VARCHAR(48) PRIMARY KEY, visit_id VARCHAR(48) NOT NULL, intent_key VARCHAR(80) NOT NULL,
  kind VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL CHECK(kind IN ('EXAM','LAB','PROCEDURE','RX')),
  title VARCHAR(120) NOT NULL, issued_by VARCHAR(48) NOT NULL, issued_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  UNIQUE(visit_id,intent_key), FOREIGN KEY(visit_id) REFERENCES op_visit(id), FOREIGN KEY(issued_by) REFERENCES account(id),
  INDEX(kind,issued_at)
);
-- order_id 既是外键也是主键，保证一单最多一份执行结果。done_at 是执行回传时间，reviewed_at 是医生已阅时间。
CREATE TABLE op_fulfillment (
  order_id VARCHAR(48) PRIMARY KEY, result_text VARCHAR(600) NOT NULL, done_by VARCHAR(48) NOT NULL,
  done_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  reviewed_by VARCHAR(48), reviewed_at DATETIME(6),
  CHECK ((reviewed_by IS NULL) = (reviewed_at IS NULL)), FOREIGN KEY(reviewed_by) REFERENCES account(id),
  FOREIGN KEY(order_id) REFERENCES op_order(id), FOREIGN KEY(done_by) REFERENCES account(id)
);

-- F17：虚构面板定义必填的指标和单位。复合主键让一张单上的每项指标只出现一次。
CREATE TABLE lab_metric (
  code VARCHAR(24) PRIMARY KEY,
  label VARCHAR(48) NOT NULL,
  unit VARCHAR(20) NOT NULL
);
CREATE TABLE lab_value (
  order_id VARCHAR(48) NOT NULL,
  metric_code VARCHAR(24) NOT NULL,
  numeric_value DECIMAL(12,4) NOT NULL,
  PRIMARY KEY(order_id,metric_code),
  FOREIGN KEY(order_id) REFERENCES op_fulfillment(order_id),
  FOREIGN KEY(metric_code) REFERENCES lab_metric(code)
);
-- F19：每张教学处方签发一项药品，需多项时可分别开单。签发值与实际发放值分开追溯。
CREATE TABLE rx_item (
  order_id VARCHAR(48) PRIMARY KEY,
  drug VARCHAR(80) NOT NULL,
  spec VARCHAR(60) NOT NULL,
  quantity INT NOT NULL CHECK(quantity BETWEEN 1 AND 999),
  FOREIGN KEY(order_id) REFERENCES op_order(id)
);
CREATE TABLE rx_dispensing (
  order_id VARCHAR(48) PRIMARY KEY,
  verified_patient_id VARCHAR(48) NOT NULL,
  drug VARCHAR(80) NOT NULL,
  spec VARCHAR(60) NOT NULL,
  quantity INT NOT NULL CHECK(quantity BETWEEN 1 AND 999),
  FOREIGN KEY(order_id) REFERENCES op_fulfillment(order_id),
  FOREIGN KEY(verified_patient_id) REFERENCES patient(id)
);
-- F20–F22：权限取自登记岗绑定的院区，不从浏览器参数推断。
CREATE TABLE admission_scope (
  account_id VARCHAR(48) PRIMARY KEY,
  campus_id VARCHAR(48) NOT NULL,
  FOREIGN KEY(account_id) REFERENCES account(id),
  FOREIGN KEY(campus_id) REFERENCES campus(id)
);
-- visit_id 的唯一性：一次原门诊最多生成一份转住院申请。
CREATE TABLE transfer_request (
  id VARCHAR(48) PRIMARY KEY,
  visit_id VARCHAR(48) NOT NULL UNIQUE,
  target_dept VARCHAR(48) NOT NULL,
  reason VARCHAR(240) NOT NULL,
  requested_by VARCHAR(48) NOT NULL,
  requested_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  FOREIGN KEY(visit_id) REFERENCES op_visit(id),
  FOREIGN KEY(target_dept) REFERENCES department(id),
  FOREIGN KEY(requested_by) REFERENCES account(id)
);
-- request_id 的唯一性：一份申请最多办一次入院；存在这条行才是“已入院”，与门诊结诊分开。
CREATE TABLE admission (
  id VARCHAR(48) PRIMARY KEY,
  request_id VARCHAR(48) NOT NULL UNIQUE,
  registered_by VARCHAR(48) NOT NULL,
  registered_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  FOREIGN KEY(request_id) REFERENCES transfer_request(id),
  FOREIGN KEY(registered_by) REFERENCES account(id)
);
-- NF06：只记岗位、账号、动作、业务编号及结果码；不记病历文本、处方明细及口令。
CREATE TABLE clinical_audit (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  actor_id VARCHAR(48) NOT NULL,
  actor_role VARCHAR(16) NOT NULL,
  action_name VARCHAR(40) NOT NULL,
  ref_id VARCHAR(80) NOT NULL,
  outcome VARCHAR(8) NOT NULL CHECK(outcome IN ('SUCCESS','REJECT')),
  result_code VARCHAR(48) NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  FOREIGN KEY(actor_id) REFERENCES account(id),
  INDEX(ref_id,id)
);
