package fvs.poc.m2;

import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class M2Application {

  public static void main(String[] args) {
    SpringApplication.run(M2Application.class, args);
  }

  // 인증서 유효기간 확인에 쓴다. 테스트는 고정 시계를 주입한다.
  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }
}
