-- Fictional catalog; demo identities and BCrypt hashes are initialized from CLINIC_DEMO_PASSWORD by Spring.
-- Seed files may be imported in a separate client session.
SET NAMES utf8mb4;
SET time_zone='+00:00';
-- 以下院区、科室、医生和费用均为虚构教学数据；账号在应用启动时建立，并非真实医院资料。
INSERT INTO campus VALUES('east','东院区'),('west','西院区');
INSERT INTO department(id,name,scope,limits_text,status) VALUES('general','全科门诊','日常健康咨询、复诊分流','仅模拟预约，不提供诊疗','ACTIVE'),('joint','关节门诊','关节活动与运动咨询',NULL,'ACTIVE');
INSERT INTO dept_guide VALUES('general','east','一层蓝色服务台｜提前15分钟报到｜咨询：东区服务台'),('general','west','一层西区大厅｜提前10分钟报到｜咨询：西区服务台'),('joint','east','二层绿色服务台｜提前10分钟报到｜咨询：关节门诊');
INSERT INTO doctor(id,department_id,name,scope) VALUES('d1','general','林医生','日常健康咨询'),('d2','general','周医生','健康咨询和复诊'),('d3','joint','秦医生','运动与关节咨询');
-- 两条样例规则初始都是已发布状态；标签另存于下一张表。自行创建的草稿只有发布后才参与匹配。
INSERT INTO triage_rule(id,version,department_id,reason,status) VALUES('rule-g',1,'general','接诊范围含日常咨询与复诊','PUBLISHED'),('rule-j',1,'joint','接诊范围含关节与运动咨询','PUBLISHED');
INSERT INTO triage_rule_tag(rule_id,version,tag,display_order) VALUES('rule-g',1,'健康咨询',1),('rule-g',1,'复诊',2),('rule-g',1,'全科',3),('rule-j',1,'关节',1),('rule-j',1,'运动',2),('rule-j',1,'活动',3);
SET @d=DATE_ADD(DATE(UTC_TIMESTAMP()+INTERVAL 8 HOUR),INTERVAL 2 DAY);
-- 演示排班日期随初始化日期推算，方便在新数据库直接预约；已有数据不会因页面刷新而更新。
INSERT INTO schedule(id,doctor_id,campus_id,local_day,status,cancel_cutoff,reschedule_cutoff,guide_override) VALUES
('sc1','d1','east',@d,'OPEN',TIMESTAMP(@d,'00:00:00'),TIMESTAMP(@d,'00:00:00'),NULL),
('sc2','d2','east',@d,'OPEN',TIMESTAMP(@d,'00:00:00'),TIMESTAMP(@d,'00:00:00'),NULL),
('sc3','d1','west',@d+INTERVAL 1 DAY,'OPEN',TIMESTAMP(@d+INTERVAL 1 DAY,'00:00:00'),TIMESTAMP(@d+INTERVAL 1 DAY,'00:00:00'),NULL),
('sc4','d3','east',@d,'OPEN',TIMESTAMP(@d,'00:00:00'),TIMESTAMP(@d,'00:00:00'),NULL);
INSERT INTO slot VALUES('s1','sc1',TIMESTAMP(@d,'01:00:00'),TIMESTAMP(@d,'01:30:00'),3,1500),('s2','sc1',TIMESTAMP(@d,'06:00:00'),TIMESTAMP(@d,'06:30:00'),2,1500),('s3','sc2',TIMESTAMP(@d,'02:00:00'),TIMESTAMP(@d,'02:30:00'),1,2500),('s4','sc3',TIMESTAMP(@d+INTERVAL 1 DAY,'01:00:00'),TIMESTAMP(@d+INTERVAL 1 DAY,'01:30:00'),2,1500),('s5','sc4',TIMESTAMP(@d,'03:00:00'),TIMESTAMP(@d,'03:30:00'),3,1800);
-- 纯演示指标；不含真实化验阈值、药品和临床建议。
INSERT INTO lab_metric VALUES('IDX_A','模拟指标甲','U-A'),('IDX_B','模拟指标乙','U-B');
