package fvs.poc.m1;

import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.tomcat.TomcatConnectorCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * M-1의 CA 폐기 정보: 고객사 CA가 서명한 CRL 파일을 Tomcat의 TLS 설정에 지정한다 (SC-G1A-05).
 *
 * <p>Spring Boot의 SSL 설정 속성에는 CRL 항목이 없어 공개 확장 지점인 TomcatConnectorCustomizer(E2)를 쓴다.
 * 이 커스터마이저는 SSL 번들을 적용한 뒤에 실행된다 (SRC-49). CRL 파일을 지정하면 Tomcat이 PKIX 폐기 확인을
 * 켠다 (SRC-46). 실행 중에 CRL 파일을 바꿨을 때 반영되는지는 확인하지 않았다.
 */
@Configuration(proxyBeanMethods = false)
class CrlConfiguration {

  @Bean
  TomcatConnectorCustomizer crlCustomizer(@Value("${fvs.poc.m1.crl-file}") String crlFile) {
    // 빈 값이면 Tomcat이 폐기 확인 없이 기동하므로 거부한다.
    if (crlFile.isBlank()) {
      throw new IllegalStateException("fvs.poc.m1.crl-file must not be blank");
    }
    return connector -> {
      if (!(connector.getProtocolHandler() instanceof AbstractHttp11Protocol<?> protocol)
        || protocol.findSslHostConfigs().length == 0) {
        throw new IllegalStateException("no TLS host configuration to apply the CRL to");
      }
      for (SSLHostConfig sslHostConfig : protocol.findSslHostConfigs()) {
        sslHostConfig.setCertificateRevocationListFile(crlFile);
      }
    };
  }
}
