package fvs.poc.m2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import fvs.poc.scenarios.TestPki;
import fvs.poc.scenarios.TlsTestClient;
import jakarta.servlet.Filter;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.cert.CertificateExpiredException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLException;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedKeyManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * G1-a SC-G1A-01 ~ 07 (M-2)와 기본 검증기 교체의 회귀 시나리오. 실제 TLS 연결로 애플리케이션이 직접 종료하는
 * 리스너에 접속한다.
 *
 * <p>서버는 CA 검증 없이 클라이언트 인증서를 요구하고({@link SelfSignedClientTrustManager}), 요청마다 발급자 = 주체,
 * 유효기간, 등록 공개키, 고객사 활성 여부를 확인한다({@link RegisteredKeyFilter}). SC-G1A-03은 plan.md에서 M-1 구성으로
 * 정의돼 M-2에는 해당하지 않는다. SC-G1A-08은 JSSE 핸드셰이크 로그로 판정한다 (g1-a.md).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class G1aM2ScenarioTest {

  private static final String HOST = "localhost";
  private static final String PATH = "/client-certificate";
  private static final String CLIENT_DN = "CN=client-1,O=FVS PoC Customer";
  private static final String CUSTOMER_ID = "customer-1";
  // TestPki가 키 저장소에 쓰는 별칭
  private static final String ALIAS = "key";

  @TempDir
  static Path pkiDir;

  static TestPki pki;
  static Path clientTrust;
  static Path wrongClientTrust;
  static Path validClient;
  static Path expiredClient;
  static Path unregisteredClient;
  static Path caIssuedClient;
  static Path sha224Client;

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
    clientTrust = pki.trustStore("client-trust", server);

    String[] leaf = {"ku:c=digitalSignature", "eku=clientAuth"};
    validClient = pki.selfSigned("client-valid", CLIENT_DN, leaf);
    // 3일 전부터 1일간 유효: 그저께 만료
    expiredClient = pki.selfSigned("client-expired", CLIENT_DN, "-3d", 1, "SHA256withECDSA", leaf);
    // 서명 알고리즘만 SC-G1A-01과 다르다: SHA224withECDSA는 SunJSSE가 TLS 1.3 서명 방식으로 지원하지 않는다
    sha224Client = pki.selfSigned("client-sha224", CLIENT_DN, null, 2, "SHA224withECDSA", leaf);
    unregisteredClient = pki.selfSigned("client-unregistered", CLIENT_DN, leaf);
    Path clientCa = pki.selfSigned("client-ca", "CN=FVS PoC Client CA", "bc:c=ca:true", "ku:c=keyCertSign,cRLSign");
    caIssuedClient = pki.issue(clientCa, "client-ca-issued", CLIENT_DN, null, 1, leaf);
    // 클라이언트가 서버 인증서를 서명하지 않은 CA만 신뢰한다
    wrongClientTrust = pki.trustStore("client-wrong-trust", clientCa);

    registry.add("spring.ssl.bundle.jks.m2.keystore.location", () -> server.toUri().toString());
    registry.add("spring.ssl.bundle.jks.m2.keystore.password", pki::password);
    registry.add("spring.ssl.bundle.jks.m2.keystore.type", () -> "PKCS12");
  }

  @BeforeEach
  void reset() {
    requestCounter.count.set(0);
    requestCounter.remotePorts.clear();
    customers.register(CUSTOMER_ID, publicKey(validClient));
    // 일부 테스트만 등록하는 고객사의 키가 다른 테스트에 남지 않게 지운다 (실행 순서와 무관하게).
    customers.removeKey("customer-expired");
    customers.removeKey("customer-ca-issued");
    customers.removeKey("customer-sha224");
  }

  @Test
  void scG1a01_registeredSelfSignedCertificate_isObtainedByApplication() throws Exception {
    assertSelfSigned(pki.certificate(validClient));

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
  void scG1a04_expiredSelfSignedCertificateWithRegisteredKey_isRejectedByApplication() throws Exception {
    X509Certificate certificate = pki.certificate(expiredClient);
    // 전제: 자체 서명이고 키가 등록돼 있으며, 만료됐다는 점만 SC-G1A-01과 다르다
    certificate.verify(certificate.getPublicKey());
    assertThatThrownBy(certificate::checkValidity).isInstanceOf(CertificateExpiredException.class);
    customers.register("customer-expired", certificate.getPublicKey());

    TlsTestClient.Result result = connect("SC-G1A-04", expiredClient);

    assertThat(result.clientCertificateSent()).isTrue();
    assertRejectedByApplication(result, "outside-validity");
  }

  @Test
  void scG1a05_removedKey_isRejectedOnNewConnection() {
    TlsTestClient.Result before = connect("SC-G1A-05 before-removal", validClient);
    customers.removeKey(CUSTOMER_ID);
    AtomicInteger selections = new AtomicInteger();
    TlsTestClient.Result after = evidence("SC-G1A-05 after-removal",
      TlsTestClient.get(pki.sslContext(validClient, clientTrust, selections), HOST, port, PATH));

    assertThat(before.status()).isEqualTo(200);
    // 새 연결: 새 SSLContext라 세션 재개 없이 전체 핸드셰이크로 인증서를 다시 보냈다
    assertThat(selections.get()).isEqualTo(1);
    assertThat(after.protocol()).isEqualTo("TLSv1.3");
    assertThat(after.status()).isEqualTo(403);
    assertThat(after.body()).isEqualTo("unregistered");
  }

  @Test
  void scG1a06_customerDeactivatedWhileConnectionIsKept_isRejectedOnNextRequest() {
    List<TlsTestClient.Result> results = TlsTestClient.getTwice(pki.sslContext(validClient, clientTrust),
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
  void scG1a07_resumedSessionAfterKeyRemoval_isRejectedByApplication() {
    AtomicInteger certificateSelections = new AtomicInteger();
    SSLContext context = pki.sslContext(validClient, clientTrust, certificateSelections);

    TlsTestClient.Result full = evidence("SC-G1A-07 full-handshake", TlsTestClient.get(context, HOST, port, PATH));
    int selectionsInFullHandshake = certificateSelections.getAndSet(0);
    customers.removeKey(CUSTOMER_ID);
    TlsTestClient.Result resumed = evidence("SC-G1A-07 resumption", TlsTestClient.get(context, HOST, port, PATH));
    System.out.printf("[evidence] SC-G1A-07 certificateSelections full=%d resumption=%d remotePorts=%s%n",
      selectionsInFullHandshake, certificateSelections.get(), requestCounter.remotePorts);

    assertThat(full.status()).isEqualTo(200);
    assertThat(selectionsInFullHandshake).as("full handshake: server requested a certificate").isPositive();
    // 재개 판단의 한 근거: 서버가 인증서를 다시 요청하지 않았다. JSSE 핸드셰이크 로그로도 확인한다 (g1-a.md).
    assertThat(certificateSelections.get()).as("resumption: no certificate request").isZero();
    assertThat(resumed.protocol()).isEqualTo("TLSv1.3");
    assertThat(resumed.status()).isEqualTo(403);
    // 애플리케이션은 재개된 세션의 인증서를 받았고, 그 공개키가 등록돼 있지 않아 거부했다.
    assertThat(resumed.body()).isEqualTo("unregistered");
    assertThat(requestCounter.remotePorts).hasSize(2);
  }

  @Test
  void sameSubjectDnWithUnregisteredKey_isRejectedByApplication() throws Exception {
    X509Certificate certificate = pki.certificate(unregisteredClient);
    assertSelfSigned(certificate);
    assertThat(certificate.getSubjectX500Principal().getName()).isEqualTo(CLIENT_DN);

    TlsTestClient.Result result = connect("M-2 unregistered-key", unregisteredClient);

    assertThat(result.clientCertificateSent()).isTrue();
    assertRejectedByApplication(result, "unregistered");
  }

  // TLS 단계가 CA 체인을 검증하지 않는다는 것과, 필터가 self-issued가 아닌 인증서를 거부한다는 것을 함께 확인한다.
  @Test
  void caIssuedCertificateWithRegisteredKey_isRejectedAsNotSelfIssued() {
    X509Certificate certificate = pki.certificate(caIssuedClient);
    assertThat(certificate.getIssuerX500Principal()).isNotEqualTo(certificate.getSubjectX500Principal());
    customers.register("customer-ca-issued", certificate.getPublicKey());

    TlsTestClient.Result result = connect("M-2 ca-issued", caIssuedClient);

    assertThat(result.clientCertificateSent()).isTrue();
    assertRejectedByApplication(result, "not-self-issued");
  }

  // 기본 검증기 교체 후에도 JSSE가 CertificateVerify로 개인키 소유를 확인한다 (SRC-54).
  // 인증서는 등록된 SC-G1A-01의 것이고 개인키만 다른 키다.
  @Test
  void privateKeyNotMatchingRegisteredCertificate_isRejectedByTls() throws Exception {
    X509Certificate certificate = pki.certificate(validClient);
    PrivateKey otherKey = privateKey(unregisteredClient);
    assertThat(customers.findByKey(certificate.getPublicKey())).isPresent();

    SSLContext context = mismatchedKeyContext(validClient, otherKey);
    TlsTestClient.Result result = evidence("M-2 private-key-mismatch", TlsTestClient.get(context, HOST, port, PATH));

    assertThat(result.clientCertificateSent()).isTrue();
    assertRejectedByTls(result, "handshake_failure");
  }

  // 기본 검증기 교체 후에도 JSSE가 신뢰 관리자 래퍼로 인증서 체인의 알고리즘 제약을 확인한다 (SRC-55).
  // 인증서는 등록된 P-256 키의 자체 서명 인증서이고, 서명 알고리즘(SHA224withECDSA)만 SC-G1A-01(SHA256withECDSA)과 다르다.
  // 서버가 TLS 1.3에서 지원하는 서명 방식 목록에 없는 알고리즘이라 거부된다. JDK 비활성 알고리즘 설정의 다른 조건은
  // 이 테스트가 확인하지 않는다.
  @Test
  void certificateSignedWithAlgorithmOutsideSupportedSignatureSchemes_isRejectedByTls() throws Exception {
    X509Certificate certificate = pki.certificate(sha224Client);
    assertSelfSigned(certificate);
    assertThat(certificate.getSigAlgName()).isEqualTo("SHA224withECDSA");
    assertThat(pki.certificate(validClient).getSigAlgName()).isEqualTo("SHA256withECDSA");
    // 레지스트리는 EC P-256 키만 등록한다 (D-X75)
    customers.register("customer-sha224", certificate.getPublicKey());

    TlsTestClient.Result result = connect("M-2 sha224-signed", sha224Client);

    assertThat(result.clientCertificateSent()).isTrue();
    assertRejectedByTls(result, "certificate_unknown");
  }

  // 실제 ERROR 디스패치: Tomcat은 /WEB-INF 아래 요청을 필터 체인 전에 404로 끝내고 오류 페이지(/error)로 ERROR
  // 디스패치한다. 요청 카운터는 REQUEST 디스패치만 받으므로 0이면 거부가 ERROR 디스패치에서 일어났다는 뜻이다.
  @Test
  void tomcatErrorDispatch_requiresRegisteredKey() {
    String path = "/WEB-INF/web.xml";
    TlsTestClient.Result unregistered = evidence("M-2 error-dispatch unregistered",
      TlsTestClient.get(pki.sslContext(unregisteredClient, clientTrust), HOST, port, path));
    TlsTestClient.Result registered = evidence("M-2 error-dispatch registered",
      TlsTestClient.get(pki.sslContext(validClient, clientTrust), HOST, port, path));

    assertThat(unregistered.status()).isEqualTo(403);
    assertThat(unregistered.body()).isEqualTo("unregistered");
    // 대조군: 등록 키면 같은 ERROR 디스패치가 필터를 통과해 Spring의 오류 응답(404)이 나온다
    assertThat(registered.status()).isEqualTo(404);
    assertThat(registered.body()).contains("\"path\":\"" + path + "\"");
    assertThat(requestCounter.count.get()).as("REQUEST dispatch must not reach the filter chain").isZero();
  }

  // 인증 필터 우회 경로: 컨트롤러가 없는 경로와 오류 경로도 등록 키 대조를 거친다.
  @Test
  void unmappedAndErrorPaths_requireRegisteredKey() {
    for (String path : new String[] {"/not-mapped", "/error"}) {
      requestCounter.count.set(0);
      TlsTestClient.Result result = evidence("M-2 path " + path,
        TlsTestClient.get(pki.sslContext(unregisteredClient, clientTrust), HOST, port, path));

      assertThat(result.status()).as(path).isEqualTo(403);
      assertThat(result.body()).as(path).isEqualTo("unregistered");
    }
  }

  // 클라이언트의 서버 인증서 검증은 서버의 신뢰 관리자 교체와 무관하게 유지된다.
  @Test
  void clientStillRejectsServerCertificateItDoesNotTrust() {
    TlsTestClient.Result result = evidence("M-2 client-server-verification",
      TlsTestClient.get(pki.sslContext(validClient, wrongClientTrust), HOST, port, PATH));

    assertThat(result.handshakeCompleted()).isFalse();
    assertThat(result.failure()).isInstanceOf(SSLException.class).hasMessageContaining("PKIX path building failed");
    assertThat(requestCounter.count.get()).isZero();
  }

  private TlsTestClient.Result connect(String scenario, Path clientKeyStore) {
    return evidence(scenario, TlsTestClient.get(pki.sslContext(clientKeyStore, clientTrust), HOST, port, PATH));
  }

  // 실행 증거: 거부 단계(클라이언트 관점의 핸드셰이크 완료 여부), TLS 버전, 응답 또는 실패 원인
  private TlsTestClient.Result evidence(String scenario, TlsTestClient.Result result) {
    IOException failure = result.failure();
    System.out.printf("[evidence] %s handshakeCompleted=%s clientCertificateSent=%s protocol=%s status=%s body=%s "
        + "appRequests=%d failure=%s%n",
      scenario, result.handshakeCompleted(), result.clientCertificateSent(), result.protocol(), result.status(),
      result.status() == null || result.status() == 200 ? null : result.body(), requestCounter.count.get(),
      failure == null ? null : failure.getClass().getName() + ": " + failure.getMessage());
    return result;
  }

  // 기대 alert는 TLS 1.3에서 관찰한 JSSE 동작이다. JSSE의 "Received fatal alert"는 서버가 보낸 alert를 뜻한다.
  private void assertRejectedByTls(TlsTestClient.Result result, String expectedAlert) {
    assertThat(result.protocol()).as("expected alerts were observed with TLS 1.3").isEqualTo("TLSv1.3");
    assertThat(result.status()).as("HTTP response must not be returned").isNull();
    assertThat(result.failure()).isInstanceOf(SSLException.class)
      .hasMessageContaining("Received fatal alert: " + expectedAlert);
    assertThat(requestCounter.count.get()).as("request must not reach the application").isZero();
  }

  // TLS는 수락했고(요청이 애플리케이션에 도달) 등록 키 대조 필터가 거부했다.
  private void assertRejectedByApplication(TlsTestClient.Result result, String reason) {
    assertThat(result.protocol()).isEqualTo("TLSv1.3");
    assertThat(result.status()).isEqualTo(403);
    assertThat(result.body()).isEqualTo(reason);
    assertThat(requestCounter.count.get()).isEqualTo(1);
  }

  private static void assertSelfSigned(X509Certificate certificate) throws Exception {
    assertThat(certificate.getIssuerX500Principal()).isEqualTo(certificate.getSubjectX500Principal());
    certificate.verify(certificate.getPublicKey());
    certificate.checkValidity();
  }

  private static PublicKey publicKey(Path keyStore) {
    return pki.certificate(keyStore).getPublicKey();
  }

  private static KeyStore load(Path path) throws Exception {
    KeyStore store = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(path)) {
      store.load(in, pki.password().toCharArray());
    }
    return store;
  }

  private static PrivateKey privateKey(Path keyStore) throws Exception {
    return (PrivateKey) load(keyStore).getKey(ALIAS, pki.password().toCharArray());
  }

  // certificateFrom의 인증서 체인과 다른 개인키를 함께 보내는 클라이언트. 서버 인증서·호스트 이름 검증은 그대로 둔다.
  private static SSLContext mismatchedKeyContext(Path certificateFrom, PrivateKey privateKey) throws Exception {
    X509Certificate[] chain = Arrays.stream(load(certificateFrom).getCertificateChain(ALIAS))
      .map(X509Certificate.class::cast)
      .toArray(X509Certificate[]::new);
    KeyManager keyManager = new X509ExtendedKeyManager() {
      @Override
      public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) {
        return ALIAS;
      }

      @Override
      public String chooseEngineClientAlias(String[] keyType, Principal[] issuers, SSLEngine engine) {
        return ALIAS;
      }

      @Override
      public String[] getClientAliases(String keyType, Principal[] issuers) {
        return new String[] {ALIAS};
      }

      @Override
      public String[] getServerAliases(String keyType, Principal[] issuers) {
        return null;
      }

      @Override
      public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) {
        return null;
      }

      @Override
      public X509Certificate[] getCertificateChain(String alias) {
        return chain;
      }

      @Override
      public PrivateKey getPrivateKey(String alias) {
        return privateKey;
      }
    };
    TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    tmf.init(load(clientTrust));
    SSLContext context = SSLContext.getInstance("TLS");
    context.init(new KeyManager[] {keyManager}, tmf.getTrustManagers(), null);
    return context;
  }

  @TestConfiguration
  static class RequestCounterConfiguration {

    @Bean
    RequestCounter requestCounter() {
      return new RequestCounter();
    }

    // 애플리케이션 도달을 등록 키 대조보다 먼저 센다.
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
