// M-2: 애플리케이션이 TLS를 직접 종료하고, 컨테이너는 CA 검증 없이 클라이언트 인증서를 요구하며,
// 애플리케이션이 등록된 공개키와 대조한다 (G1-a).
plugins {
  java
}

java {
  toolchain {
    languageVersion = JavaLanguageVersion.of(25)
  }
}

repositories {
  mavenCentral()
}

dependencies {
  // D-X04: Spring Boot 4.2.0
  implementation(platform("org.springframework.boot:spring-boot-dependencies:4.2.0"))
  implementation("org.springframework.boot:spring-boot-starter-webmvc")

  testImplementation("org.springframework.boot:spring-boot-starter-test")
  testImplementation(project(":scenarios"))
  testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
  useJUnitPlatform()
}
