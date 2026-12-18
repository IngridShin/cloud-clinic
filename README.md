# 云脑诊疗平台 · Cloud Clinic

单院多院区的智能导诊与预约挂号课程实训。系统支持规则导诊、医生比较、挂号与退号、授权代办、安全改约、余号候补和站内消息；工作人员可维护排班、号源、报到指引和导诊规则。所有数据均为模拟数据，不用于真实诊疗。

## 从这里开始

- [完整源码（`development` 分支）](https://github.com/IngridShin/cloud-clinic/tree/development)
- [Windows 启动指南（Docker Desktop 或手动启动）](https://github.com/IngridShin/cloud-clinic/blob/development/docs/WINDOWS.md)
- [架构与需求映射](https://github.com/IngridShin/cloud-clinic/blob/development/docs/IMPLEMENTATION.md)
- [验收场景与测试结果](https://github.com/IngridShin/cloud-clinic/blob/development/docs/ACCEPTANCE.md)

`main` 是仓库入口；可运行代码在 `development`。在本机克隆代码：

```bash
git clone -b development https://github.com/IngridShin/cloud-clinic.git
```

技术栈：Vue 3、Spring Boot 3（JDK 17）、MySQL 8。已在 Linux 隔离环境通过 MySQL 和 Chromium 验收；Windows 启动步骤请见上方指南。
