package fvs.poc.m2;

import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.springframework.boot.tomcat.TomcatConnectorCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * M-2의 TLS 설정: 클라이언트 인증서를 필수로 요구하고 CA 검증 대신 {@link SelfSignedClientTrustManager}를 쓴다.
 *
 * <p>Spring Boot 속성으로는 신뢰 관리자를 지정할 수 없어 TomcatConnectorCustomizer(E2)로 SSLHostConfig의 공개
 * 설정을 바꾼다. 이 커스터마이저는 SSL 번들을 적용한 뒤에 실행된다 (SRC-49). Tomcat은 신뢰 관리자 클래스가 지정되면
 * 신뢰 저장소보다 그 클래스를 쓴다 (SRC-53). {@code optionalNoCA}는 이 Tomcat·JSSE 구성에서 CA 검증을 생략하지
 * 않아 쓰지 않는다 (g1-a.md).
 */
@Configuration(proxyBeanMethods = false)
class SelfSignedClientConfiguration {

  @Bean
  TomcatConnectorCustomizer selfSignedClientCustomizer() {
    return connector -> {
      if (!(connector.getProtocolHandler() instanceof AbstractHttp11Protocol<?> protocol)
        || protocol.findSslHostConfigs().length == 0) {
        throw new IllegalStateException("no TLS host configuration to apply the M-2 trust manager to");
      }
      for (SSLHostConfig sslHostConfig : protocol.findSslHostConfigs()) {
        // server.ssl.client-auth 설정과 관계없이 인증서 없는 연결을 TLS 단계에서 거부한다.
        sslHostConfig.setCertificateVerification("required");
        sslHostConfig.setTrustManagerClassName(SelfSignedClientTrustManager.class.getName());
      }
    };
  }
}
