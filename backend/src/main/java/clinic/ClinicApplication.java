package clinic;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 后端启动入口。Spring 从 clinic 包向下发现控制器和服务；定时任务负责释放过期暂锁、投递通知。 */
@SpringBootApplication
@EnableScheduling
public class ClinicApplication {
  public static void main(String[] args) {
    SpringApplication.run(ClinicApplication.class, args);
  }
}
