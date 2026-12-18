-- ONLY in the disposable test DB created by local-mysql.sh.
CREATE TEMPORARY TABLE digit (n INT PRIMARY KEY);
INSERT INTO digit VALUES (0),(1),(2),(3),(4),(5),(6),(7),(8),(9);
CREATE TEMPORARY TABLE nn100 (n INT PRIMARY KEY);
CREATE TEMPORARY TABLE digit_copy AS SELECT n FROM digit;
INSERT INTO nn100 SELECT a.n*10+b.n FROM digit a JOIN digit_copy b;
INSERT INTO department(id,name,status) VALUES ('load-dep','性能测试模拟科室','ACTIVE');
INSERT INTO dept_guide VALUES('load-dep','east','测试服务台｜提前10分钟｜人工咨询');
INSERT INTO doctor(id,department_id,name,scope) SELECT CONCAT('load-dr-',n),'load-dep',CONCAT('演示医生',n),'仅性能测试' FROM nn100;
SET @date0=DATE_ADD(DATE(UTC_TIMESTAMP()+INTERVAL 8 HOUR),INTERVAL 20 DAY);
INSERT INTO schedule(id,doctor_id,campus_id,local_day,status,cancel_cutoff,reschedule_cutoff)
SELECT CONCAT('load-sc-',a.n,'-',b.n),CONCAT('load-dr-',a.n),'east',DATE_ADD(@date0,INTERVAL b.n DAY),'OPEN',TIMESTAMP(DATE_ADD(@date0,INTERVAL b.n DAY),'00:00:00'),TIMESTAMP(DATE_ADD(@date0,INTERVAL b.n DAY),'00:00:00') FROM nn100 a JOIN digit b;
INSERT INTO slot SELECT CONCAT(sc.id,'-',digit.n),sc.id,TIMESTAMPADD(HOUR,digit.n,TIMESTAMP(sc.local_day,'00:00:00')),TIMESTAMPADD(MINUTE,30,TIMESTAMPADD(HOUR,digit.n,TIMESTAMP(sc.local_day,'00:00:00'))),3,1000 FROM schedule sc JOIN digit WHERE sc.id LIKE 'load-sc-%';
