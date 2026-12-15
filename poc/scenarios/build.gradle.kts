// 테스트 고객사 클라이언트와 테스트 인증서 생성 (PoC 계획 1.2절). 후보별 모듈의 테스트가 공유한다.
plugins {
  `java-library`
}

java {
  toolchain {
    languageVersion = JavaLanguageVersion.of(25)
  }
}
