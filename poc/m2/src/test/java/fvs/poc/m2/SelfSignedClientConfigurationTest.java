package fvs.poc.m2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.apache.catalina.connector.Connector;
import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.junit.jupiter.api.Test;

/**
 * 커스터마이저 단위 동작. 실제 HTTPS 서버에서의 적용은 G1aM2ScenarioTest가 확인한다.
 */
class SelfSignedClientConfigurationTest {

  @Test
  void connectorWithoutTlsHostConfig_isRejected() {
    Connector connector = new Connector();
    assertThat(((AbstractHttp11Protocol<?>) connector.getProtocolHandler()).findSslHostConfigs()).isEmpty();

    assertThatThrownBy(() -> new SelfSignedClientConfiguration().selfSignedClientCustomizer().customize(connector))
      .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void everyTlsHostConfig_requiresCertificateAndUsesTheM2TrustManager() {
    Connector connector = new Connector();
    AbstractHttp11Protocol<?> protocol = (AbstractHttp11Protocol<?>) connector.getProtocolHandler();
    SSLHostConfig defaultHost = new SSLHostConfig();
    SSLHostConfig namedHost = new SSLHostConfig();
    namedHost.setHostName("customer.example");
    // 전제: client-auth를 지정하지 않으면 Spring Boot가 none으로 만든다 (SRC-43). 커스터마이저가 바꿔야 한다.
    namedHost.setCertificateVerification("none");
    protocol.addSslHostConfig(defaultHost);
    protocol.addSslHostConfig(namedHost);

    new SelfSignedClientConfiguration().selfSignedClientCustomizer().customize(connector);

    for (SSLHostConfig config : new SSLHostConfig[] {defaultHost, namedHost}) {
      assertThat(config.getCertificateVerification()).isEqualTo(SSLHostConfig.CertificateVerification.REQUIRED);
      assertThat(config.getTrustManagerClassName()).isEqualTo(SelfSignedClientTrustManager.class.getName());
    }
  }
}
