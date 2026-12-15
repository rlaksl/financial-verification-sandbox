package fvs.poc.m1;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.apache.catalina.connector.Connector;
import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * CRL 설정의 실패 경로. 1·2는 Spring 컨텍스트 시작 실패까지, 3·4는 커스터마이저 단위 동작까지만 확인한다.
 * 실제 HTTPS 서버의 기동 실패는 이 테스트로 확인하지 않는다.
 */
class CrlConfigurationTest {

  // 애플리케이션처럼 placeholder를 엄격하게 해석하도록 자동 구성을 넣는다.
  private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
    .withConfiguration(AutoConfigurations.of(PropertyPlaceholderAutoConfiguration.class))
    .withUserConfiguration(CrlConfiguration.class);

  @Test
  void missingCrlFile_failsContextStartup() {
    contextRunner.run(context -> {
      assertThat(context).hasFailed();
      assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("fvs.poc.m1.crl-file");
    });
  }

  @Test
  void blankCrlFile_failsContextStartup() {
    contextRunner.withPropertyValues("fvs.poc.m1.crl-file= ").run(context -> {
      assertThat(context).hasFailed();
      assertThat(context.getStartupFailure()).rootCause().hasMessage("fvs.poc.m1.crl-file must not be blank");
    });
  }

  @Test
  void connectorWithoutTlsHostConfig_isRejected() {
    Connector connector = new Connector();
    // 전제: TLS 설정이 없는 HTTP/1.1 커넥터
    assertThat(((AbstractHttp11Protocol<?>) connector.getProtocolHandler()).findSslHostConfigs()).isEmpty();

    assertThatThrownBy(() -> new CrlConfiguration().crlCustomizer("client-ca.crl").customize(connector))
      .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void crlFile_isSetOnEveryTlsHostConfig() {
    Connector connector = new Connector();
    AbstractHttp11Protocol<?> protocol = (AbstractHttp11Protocol<?>) connector.getProtocolHandler();
    SSLHostConfig defaultHost = new SSLHostConfig();
    SSLHostConfig namedHost = new SSLHostConfig();
    namedHost.setHostName("customer.example");
    protocol.addSslHostConfig(defaultHost);
    protocol.addSslHostConfig(namedHost);

    new CrlConfiguration().crlCustomizer("client-ca.crl").customize(connector);

    assertThat(defaultHost.getCertificateRevocationListFile()).isEqualTo("client-ca.crl");
    assertThat(namedHost.getCertificateRevocationListFile()).isEqualTo("client-ca.crl");
  }
}
