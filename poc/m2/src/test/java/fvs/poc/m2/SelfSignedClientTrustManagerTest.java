package fvs.poc.m2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.lang.reflect.Modifier;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import javax.net.ssl.X509ExtendedTrustManager;
import org.junit.jupiter.api.Test;

/**
 * 기본 검증기 교체의 회귀 테스트 중 신뢰 관리자 단위 동작. TLS 연결에서의 동작은 G1aM2ScenarioTest가 확인한다.
 */
class SelfSignedClientTrustManagerTest {

  private final SelfSignedClientTrustManager trustManager = new SelfSignedClientTrustManager();

  @Test
  void nullOrEmptyClientChain_isRejected() {
    assertThatThrownBy(() -> trustManager.checkClientTrusted(null, "EC")).isInstanceOf(CertificateException.class);
    assertThatThrownBy(() -> trustManager.checkClientTrusted(new X509Certificate[0], "EC"))
      .isInstanceOf(CertificateException.class);
  }

  @Test
  void clientChain_isLeftToTheApplicationFilter() {
    assertThatCode(() -> trustManager.checkClientTrusted(new X509Certificate[] {mock(X509Certificate.class)}, "EC"))
      .doesNotThrowAnyException();
  }

  // 범용 Trust-All이 아니다: 서버 인증서 검증에 쓰이면 항상 거부한다.
  @Test
  void serverChain_isAlwaysRejected() {
    assertThatThrownBy(() -> trustManager.checkServerTrusted(new X509Certificate[] {mock(X509Certificate.class)}, "EC"))
      .isInstanceOf(CertificateException.class);
  }

  @Test
  void noIssuerIsAdvertised() {
    assertThat(trustManager.getAcceptedIssuers()).isEmpty();
  }

  // JSSE는 X509ExtendedTrustManager가 아닌 신뢰 관리자만 래퍼로 감싸 알고리즘 제약을 확인한다 (SRC-55).
  @Test
  void isNotAnExtendedTrustManager_soJsseKeepsAlgorithmConstraintChecks() {
    assertThat(trustManager).isNotInstanceOf(X509ExtendedTrustManager.class);
  }

  // Tomcat은 trustManagerClassName으로 공개 클래스의 인자 없는 공개 생성자를 호출한다 (SRC-53).
  @Test
  void hasPublicNoArgConstructorForTomcat() throws Exception {
    assertThat(Modifier.isPublic(SelfSignedClientTrustManager.class.getModifiers())).isTrue();
    assertThat(SelfSignedClientTrustManager.class.getConstructor().newInstance()).isNotNull();
  }
}
