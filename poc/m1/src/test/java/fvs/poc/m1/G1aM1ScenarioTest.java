package fvs.poc.m1;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import fvs.poc.scenarios.TestPki;
import fvs.poc.scenarios.TlsTestClient;
import jakarta.servlet.Filter;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PublicKey;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509CRL;
import java.security.cert.X509Certificate;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * G1-a SC-G1A-01 ~ 07 (M-1). 실제 TLS 연결로 애플리케이션이 직접 종료하는 리스너에 접속한다.
 *
 * <p>서버는 고객사 CA의 CRL로 폐기 확인을 하고(SC-G1A-05), 요청마다 등록 DN과 활성 상태를 확인한다
 * (SC-G1A-06·07). SC-G1A-01 ~ 04는 이 구성에서 다시 실행하는 회귀 시나리오이기도 하다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class G1aM1ScenarioTest {

  private static final String HOST = "localhost";
  private static final String PATH = "/client-certificate";
  private static final String CLIENT_DN = "CN=client-1,O=FVS PoC Customer";
  private static final String CUSTOMER_ID = "customer-1";

  @TempDir
  static Path pkiDir;

  static TestPki pki;
  static Path clientCa;
  static Path otherCa;
  static Path serverTrust;
  static Path validClient;
  static Path untrustedClient;
  static Path expiredClient;
  static Path revokedClient;
  static Path clientCaCrl;

  @LocalServerPort
  int port;

  @Autowired
  RequestCounter requestCounter;

  @Autowired
  CustomerRegistry customers;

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
    revokedClient = pki.issue(clientCa, "client-revoked", CLIENT_DN, null, 1, leaf);
    clientCaCrl = pki.crl(clientCa, "client-ca", pki.certificate(revokedClient));

    registry.add("spring.ssl.bundle.jks.m1.keystore.location", () -> server.toUri().toString());
    registry.add("spring.ssl.bundle.jks.m1.keystore.password", pki::password);
    registry.add("spring.ssl.bundle.jks.m1.keystore.type", () -> "PKCS12");
    registry.add("spring.ssl.bundle.jks.m1.truststore.location",
      () -> serverClientCaTrust.toUri().toString());
    registry.add("spring.ssl.bundle.jks.m1.truststore.password", pki::password);
    registry.add("spring.ssl.bundle.jks.m1.truststore.type", () -> "PKCS12");
    registry.add("fvs.poc.m1.crl-file", () -> clientCaCrl.toString());
  }

  @BeforeEach
  void reset() {
    requestCounter.count.set(0);
    requestCounter.remotePorts.clear();
    customers.register(CUSTOMER_ID, CLIENT_DN);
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

  @Test
  void scG1a05_revokedCertificate_isRejectedOnNewConnection() throws Exception {
    X509Certificate certificate = pki.certificate(revokedClient);
    PublicKey caKey = pki.certificate(clientCa).getPublicKey();
    X509CRL crl;
    try (InputStream in = Files.newInputStream(clientCaCrl)) {
      crl = (X509CRL) CertificateFactory.getInstance("X.509").generateCRL(in);
    }
    // 전제: SC-G1A-01의 인증서와 같은 DN, 같은 CA, 유효기간 안이고, CA가 서명한 CRL에 이 인증서만 올라 있다.
    // 같은 서버 구성에서 SC-G1A-01이 통과하는 것이 대조군이다.
    assertThat(certificate.getSubjectX500Principal().getName()).isEqualTo(CLIENT_DN);
    certificate.verify(caKey);
    certificate.checkValidity();
    crl.verify(caKey);
    assertThat(crl.isRevoked(certificate)).isTrue();
    assertThat(crl.isRevoked(pki.certificate(validClient))).isFalse();

    TlsTestClient.Result result = connect("SC-G1A-05", revokedClient);

    assertThat(result.clientCertificateSent()).as("server must receive the certificate").isTrue();
    assertRejectedByTls(result, "certificate_unknown");
  }

  @Test
  void scG1a06_customerDeactivatedWhileConnectionIsKept_isRejectedOnNextRequest() {
    List<TlsTestClient.Result> results = TlsTestClient.getTwice(pki.sslContext(validClient, serverTrust),
      HOST, port, PATH, () -> customers.deactivate(CUSTOMER_ID));
    for (int i = 0; i < results.size(); i++) {
      evidence("SC-G1A-06 request-" + (i + 1), results.get(i));
    }

    assertThat(results).hasSize(2);
    assertThat(results.get(0).status()).isEqualTo(200);
    assertThat(results.get(1).status()).isEqualTo(403);
    assertThat(results.get(1).body()).isEqualTo("inactive");
    // 같은 연결이었다: 서버가 본 클라이언트 포트가 같다. TLS 1.3에는 재협상이 없다.
    assertThat(results.get(1).protocol()).isEqualTo("TLSv1.3");
    assertThat(requestCounter.remotePorts).hasSize(2);
    assertThat(requestCounter.remotePorts.get(1)).isEqualTo(requestCounter.remotePorts.get(0));
  }

  @Test
  void scG1a07_resumedSessionAfterSubjectDnRemoval_isRejectedByApplication() {
    AtomicInteger certificateSelections = new AtomicInteger();
    SSLContext context = pki.sslContext(validClient, serverTrust, certificateSelections);

    TlsTestClient.Result full = evidence("SC-G1A-07 full-handshake", TlsTestClient.get(context, HOST, port, PATH));
    int selectionsInFullHandshake = certificateSelections.getAndSet(0);
    // 애플리케이션 수준의 자격 증명 폐기: 등록 DN을 지운다. CA의 인증서 폐기(CRL)는 바꾸지 않는다.
    customers.removeSubjectDn(CUSTOMER_ID);
    TlsTestClient.Result resumed = evidence("SC-G1A-07 resumption", TlsTestClient.get(context, HOST, port, PATH));
    System.out.printf("[evidence] SC-G1A-07 certificateSelections full=%d resumption=%d remotePorts=%s%n",
      selectionsInFullHandshake, certificateSelections.get(), requestCounter.remotePorts);

    assertThat(full.status()).isEqualTo(200);
    assertThat(selectionsInFullHandshake).as("full handshake: server requested a certificate").isPositive();
    // 재개 판단의 한 근거: 서버가 인증서를 다시 요청하지 않았다. JSSE 핸드셰이크 로그로도 확인한다 (g1-a.md).
    assertThat(certificateSelections.get()).as("resumption: no certificate request").isZero();
    assertThat(resumed.protocol()).isEqualTo("TLSv1.3");
    assertThat(resumed.status()).isEqualTo(403);
    // 애플리케이션은 재개된 세션의 인증서를 받았고, 그 DN이 등록돼 있지 않아 거부했다.
    assertThat(resumed.body()).isEqualTo("unregistered");
    assertThat(requestCounter.remotePorts).hasSize(2);
    assertThat(requestCounter.remotePorts.get(1)).as("new TCP connection").isNotEqualTo(requestCounter.remotePorts.get(0));
  }

  private TlsTestClient.Result connect(String scenario, Path clientKeyStore) {
    return evidence(scenario, TlsTestClient.get(pki.sslContext(clientKeyStore, serverTrust), HOST, port, PATH));
  }

  // 실행 증거: 거부 단계(클라이언트 관점의 핸드셰이크 완료 여부), TLS 버전, 응답 또는 실패 원인
  private static TlsTestClient.Result evidence(String scenario, TlsTestClient.Result result) {
    IOException failure = result.failure();
    System.out.printf("[evidence] %s handshakeCompleted=%s clientCertificateSent=%s protocol=%s status=%s body=%s failure=%s%n",
      scenario, result.handshakeCompleted(), result.clientCertificateSent(), result.protocol(), result.status(),
      result.status() == null || result.status() == 200 ? null : result.body(),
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

    // 애플리케이션 도달을 고객사 상태 확인보다 먼저 센다.
    @Bean
    FilterRegistrationBean<Filter> requestCountingFilter(RequestCounter counter) {
      Filter filter = (request, response, chain) -> {
        counter.count.incrementAndGet();
        counter.remotePorts.add(request.getRemotePort());
        chain.doFilter(request, response);
      };
      FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(filter);
      registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
      return registration;
    }
  }

  static class RequestCounter {
    final AtomicInteger count = new AtomicInteger();
    final List<Integer> remotePorts = new CopyOnWriteArrayList<>();
  }
}
