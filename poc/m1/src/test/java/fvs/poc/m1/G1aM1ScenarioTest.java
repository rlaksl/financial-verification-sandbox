package fvs.poc.m1;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import fvs.poc.scenarios.TestPki;
import fvs.poc.scenarios.TlsTestClient;
import jakarta.servlet.Filter;
import java.io.IOException;
import java.nio.file.Path;
import java.security.cert.CertificateExpiredException;
import java.security.cert.X509Certificate;
import java.util.Date;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * G1-a SC-G1A-01 ~ 04 (M-1). 실제 TLS 연결로 애플리케이션이 직접 종료하는 리스너에 접속한다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class G1aM1ScenarioTest {

  private static final String HOST = "localhost";
  private static final String PATH = "/client-certificate";
  private static final String CLIENT_DN = "CN=client-1,O=FVS PoC Customer";

  @TempDir
  static Path pkiDir;

  static TestPki pki;
  static Path clientCa;
  static Path otherCa;
  static Path serverTrust;
  static Path validClient;
  static Path untrustedClient;
  static Path expiredClient;

  @LocalServerPort
  int port;

  @Autowired
  RequestCounter requestCounter;

  @DynamicPropertySource
  static void tlsProperties(DynamicPropertyRegistry registry) {
    pki = new TestPki(pkiDir);
    Path server = pki.selfSigned("server", "CN=localhost,O=FVS PoC",
      "san=dns:localhost,ip:127.0.0.1", "eku=serverAuth");
    clientCa = pki.selfSigned("client-ca", "CN=FVS PoC Client CA",
      "bc:c=ca:true", "ku:c=keyCertSign,cRLSign");
    otherCa = pki.selfSigned("other-ca", "CN=Untrusted CA",
      "bc:c=ca:true", "ku:c=keyCertSign,cRLSign");
    Path serverClientCaTrust = pki.trustStore("server-trust", clientCa);
    serverTrust = pki.trustStore("client-trust", server);

    String[] leaf = {"ku:c=digitalSignature", "eku=clientAuth"};
    validClient = pki.issue(clientCa, "client-valid", CLIENT_DN, null, 1, leaf);
    untrustedClient = pki.issue(otherCa, "client-untrusted", CLIENT_DN, null, 1, leaf);
    // 2일 전부터 1일간 유효: 어제 만료
    expiredClient = pki.issue(clientCa, "client-expired", CLIENT_DN, "-2d", 1, leaf);

    registry.add("spring.ssl.bundle.jks.m1.keystore.location", () -> server.toUri().toString());
    registry.add("spring.ssl.bundle.jks.m1.keystore.password", pki::password);
    registry.add("spring.ssl.bundle.jks.m1.keystore.type", () -> "PKCS12");
    registry.add("spring.ssl.bundle.jks.m1.truststore.location",
      () -> serverClientCaTrust.toUri().toString());
    registry.add("spring.ssl.bundle.jks.m1.truststore.password", pki::password);
    registry.add("spring.ssl.bundle.jks.m1.truststore.type", () -> "PKCS12");
  }

  @BeforeEach
  void resetCounter() {
    requestCounter.count.set(0);
  }

  @Test
  void scG1a01_validCertificate_isObtainedByApplication() {
    TlsTestClient.Result result = connect("SC-G1A-01", validClient);

    assertThat(result.clientCertificateSent()).isTrue();
    assertThat(result.failure()).isNull();
    assertThat(result.status()).isEqualTo(200);
    assertThat(result.body()).isEqualTo(pki.certificate(validClient).getSubjectX500Principal().getName());
    assertThat(requestCounter.count.get()).isEqualTo(1);
  }

  @Test
  void scG1a02_noCertificate_isRejectedBeforeApplication() {
    TlsTestClient.Result result = connect("SC-G1A-02", null);

    assertThat(result.clientCertificateSent()).isFalse();
    assertRejectedByTls(result, "certificate_required");
  }

  @Test
  void scG1a03_certificateFromUntrustedCa_isRejected() throws Exception {
    X509Certificate certificate = pki.certificate(untrustedClient);
    // 전제: 같은 DN이지만 신뢰 저장소에 없는 CA가 서명했고, 유효기간 안이다
    assertThat(certificate.getSubjectX500Principal().getName()).isEqualTo(CLIENT_DN);
    certificate.verify(pki.certificate(otherCa).getPublicKey());
    assertThatThrownBy(() -> certificate.verify(pki.certificate(clientCa).getPublicKey()))
      .isInstanceOf(Exception.class);
    certificate.checkValidity();

    TlsTestClient.Result result = connect("SC-G1A-03", untrustedClient);

    assertThat(result.clientCertificateSent()).as("server must receive the certificate").isTrue();
    assertRejectedByTls(result, "certificate_unknown");
  }

  @Test
  void scG1a04_expiredCertificate_isRejected() throws Exception {
    X509Certificate certificate = pki.certificate(expiredClient);
    // 전제: 신뢰하는 CA가 서명했고 만료됐다는 점만 유효한 인증서와 다르다
    certificate.verify(pki.certificate(clientCa).getPublicKey());
    assertThatThrownBy(() -> certificate.checkValidity(new Date()))
      .isInstanceOf(CertificateExpiredException.class);

    TlsTestClient.Result result = connect("SC-G1A-04", expiredClient);

    assertThat(result.clientCertificateSent()).as("server must receive the certificate").isTrue();
    assertRejectedByTls(result, "certificate_unknown");
  }

  private TlsTestClient.Result connect(String scenario, Path clientKeyStore) {
    TlsTestClient.Result result = TlsTestClient.get(pki.sslContext(clientKeyStore, serverTrust), HOST, port, PATH);
    // 실행 증거: 거부 단계(클라이언트 관점의 핸드셰이크 완료 여부), TLS 버전, 응답 또는 실패 원인
    IOException failure = result.failure();
    System.out.printf("[evidence] %s handshakeCompleted=%s clientCertificateSent=%s protocol=%s status=%s failure=%s%n",
      scenario, result.handshakeCompleted(), result.clientCertificateSent(), result.protocol(), result.status(),
      failure == null ? null : failure.getClass().getName() + ": " + failure.getMessage());
    return result;
  }

  // 기대 alert는 TLS 1.3에서 관찰한 JSSE 동작이다. 서버의 TLS 버전은 고정하지 않으므로 협상 버전이
  // 다르면 기대값을 다시 정해야 한다. JSSE의 "Received fatal alert"는 서버가 보낸 alert를 뜻한다.
  private void assertRejectedByTls(TlsTestClient.Result result, String expectedAlert) {
    assertThat(result.protocol()).as("expected alerts were observed with TLS 1.3").isEqualTo("TLSv1.3");
    assertThat(result.status()).as("HTTP response must not be returned").isNull();
    assertThat(result.failure()).isInstanceOf(SSLException.class)
      .hasMessageContaining("Received fatal alert: " + expectedAlert);
    assertThat(requestCounter.count.get()).as("request must not reach the application").isZero();
  }

  @TestConfiguration
  static class RequestCounterConfiguration {

    @Bean
    RequestCounter requestCounter() {
      return new RequestCounter();
    }

    @Bean
    Filter requestCountingFilter(RequestCounter counter) {
      return (request, response, chain) -> {
        counter.count.incrementAndGet();
        chain.doFilter(request, response);
      };
    }
  }

  static class RequestCounter {
    final AtomicInteger count = new AtomicInteger();
  }
}
