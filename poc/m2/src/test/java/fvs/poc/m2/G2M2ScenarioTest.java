package fvs.poc.m2;

import static org.assertj.core.api.Assertions.assertThat;

import fvs.poc.scenarios.TestPki;
import fvs.poc.scenarios.TlsTestClient;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import java.io.IOException;
import java.nio.file.Path;
import java.security.cert.X509Certificate;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * G2 M-2 등록 키 대조 중 G1-a 테스트로 확인하지 않은 경우만 실행한다. SC-G2-01·03·04와 SC-G2-05의 새 연결·세션
 * 재개는 {@link G1aM2ScenarioTest}를 다시 실행해 증거로 삼는다 (g2.md).
 *
 * <p>ASYNC 디스패치 확인용 비동기 엔드포인트는 이 테스트의 컨텍스트에만 있다. 운영 코드에는 비동기 경로가 없다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class G2M2ScenarioTest {

  private static final String HOST = "localhost";
  private static final String PATH = "/client-certificate";
  private static final String ASYNC_PATH = "/async-probe";
  private static final String CLIENT_DN = "CN=client-1,O=FVS PoC Customer";
  private static final String OTHER_DN = "CN=client-2,O=FVS PoC Other Customer";
  private static final String CUSTOMER_ID = "customer-1";

  @TempDir
  static Path pkiDir;

  static TestPki pki;
  static Path clientTrust;
  static Path validClient;
  static Path otherSubjectClient;

  @LocalServerPort
  int port;

  @Autowired
  RequestLog requestLog;

  @Autowired
  AsyncProbeController asyncProbe;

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
    // SC-G2-03(G1-a의 같은 주체명 테스트)과 달리 주체명도 등록된 인증서와 다르다
    otherSubjectClient = pki.selfSigned("client-other-subject", OTHER_DN, leaf);

    registry.add("spring.ssl.bundle.jks.m2.keystore.location", () -> server.toUri().toString());
    registry.add("spring.ssl.bundle.jks.m2.keystore.password", pki::password);
    registry.add("spring.ssl.bundle.jks.m2.keystore.type", () -> "PKCS12");
  }

  @BeforeEach
  void reset() {
    requestLog.clear();
    asyncProbe.beforeCompletion.set(() -> {
    });
    asyncProbe.completions.set(0);
    customers.register(CUSTOMER_ID, pki.certificate(validClient).getPublicKey());
  }

  @Test
  void scG2_02_unregisteredCertificateWithOtherSubject_isRejectedByApplication() throws Exception {
    X509Certificate certificate = pki.certificate(otherSubjectClient);
    assertThat(certificate.getIssuerX500Principal()).isEqualTo(certificate.getSubjectX500Principal());
    certificate.verify(certificate.getPublicKey());
    certificate.checkValidity();
    assertThat(certificate.getSubjectX500Principal().getName()).isEqualTo(OTHER_DN);
    assertThat(customers.findByKey(certificate.getPublicKey())).isEmpty();

    TlsTestClient.Result result = evidence("SC-G2-02",
      TlsTestClient.get(pki.sslContext(otherSubjectClient, clientTrust), HOST, port, PATH));

    // TLS는 수락했고(요청이 애플리케이션에 도달) 등록 키 대조 필터가 거부했다.
    assertThat(result.clientCertificateSent()).isTrue();
    assertThat(result.protocol()).isEqualTo("TLSv1.3");
    assertThat(result.status()).isEqualTo(403);
    assertThat(result.body()).isEqualTo("unregistered");
    assertThat(requestLog.dispatches).containsExactly(DispatcherType.REQUEST);
  }

  // SC-G1A-05(새 연결)·07(세션 재개)과 달리 이미 인증된 TLS 연결을 유지한 채 키를 지운다.
  // 반영 시간: 제거 직전부터 클라이언트가 같은 연결의 다음 요청에 대한 거부 응답을 받고 연결을 닫을 때까지.
  // 제거 뒤 첫 요청의 왕복이 포함된 이 실행의 관찰값이며 상한이 아니다.
  @Test
  void scG2_05_keyRemovedWhileConnectionIsKept_isRejectedOnNextRequest() {
    AtomicLong removalStartedAt = new AtomicLong();
    List<TlsTestClient.Result> results = TlsTestClient.getTwice(pki.sslContext(validClient, clientTrust),
      HOST, port, PATH, () -> {
        removalStartedAt.set(System.nanoTime());
        customers.removeKey(CUSTOMER_ID);
      });
    long rejectionReceivedAt = System.nanoTime();
    for (int i = 0; i < results.size(); i++) {
      evidence("SC-G2-05 kept-connection request-" + (i + 1), results.get(i));
    }

    assertThat(results).hasSize(2);
    assertThat(results.get(0).status()).isEqualTo(200);
    assertThat(results.get(1).protocol()).isEqualTo("TLSv1.3");
    assertThat(results.get(1).status()).isEqualTo(403);
    assertThat(results.get(1).body()).isEqualTo("unregistered");
    // 같은 연결이었다: 서버가 본 클라이언트 포트가 같다. TLS 1.3에는 재협상이 없다.
    assertThat(requestLog.remotePorts).hasSize(2);
    assertThat(requestLog.remotePorts.get(1)).isEqualTo(requestLog.remotePorts.get(0));
    System.out.printf("[evidence] SC-G2-05 removal-to-rejection micros=%d (first request after removal)%n",
      (rejectionReceivedAt - removalStartedAt.get()) / 1_000);
  }

  // 실제 ASYNC 디스패치: REQUEST 디스패치는 등록 키로 필터를 통과하고, 비동기 처리 중에 키를 지우면 결과를 쓰는
  // ASYNC 디스패치에서 필터가 다시 대조해 거부한다. 필터가 ASYNC 디스패치를 건너뛰면 200이 된다.
  @Test
  void scG2_06_asyncDispatch_requiresRegisteredKey() {
    TlsTestClient.Result completed = evidence("SC-G2-06 async registered",
      TlsTestClient.get(pki.sslContext(validClient, clientTrust), HOST, port, ASYNC_PATH));
    List<DispatcherType> completedDispatches = List.copyOf(requestLog.dispatches);

    requestLog.clear();
    asyncProbe.completions.set(0);
    asyncProbe.beforeCompletion.set(() -> customers.removeKey(CUSTOMER_ID));
    TlsTestClient.Result removed = evidence("SC-G2-06 async key-removed-during-processing",
      TlsTestClient.get(pki.sslContext(validClient, clientTrust), HOST, port, ASYNC_PATH));

    // 대조군: 키가 남아 있으면 ASYNC 디스패치가 필터를 통과해 비동기 결과가 응답된다
    assertThat(completed.status()).isEqualTo(200);
    assertThat(completed.body()).isEqualTo(AsyncProbeController.RESULT);
    assertThat(completedDispatches).containsExactly(DispatcherType.REQUEST, DispatcherType.ASYNC);

    assertThat(asyncProbe.completions.get()).as("REQUEST dispatch passed and the async task ran").isEqualTo(1);
    assertThat(removed.status()).isEqualTo(403);
    assertThat(removed.body()).isEqualTo("unregistered");
    assertThat(requestLog.dispatches).containsExactly(DispatcherType.REQUEST, DispatcherType.ASYNC);
  }

  // 실행 증거: 핸드셰이크 완료 여부, 핸드셰이크 뒤 클라이언트 세션의 인증서 유무(세션 재개에서도 참), TLS 버전,
  // 응답 또는 실패 원인, 디스패치 유형. 디스패치는 마지막 기록 초기화 뒤 이 연결이 만든 기록이며 요청별 기록이 아니다.
  private TlsTestClient.Result evidence(String scenario, TlsTestClient.Result result) {
    IOException failure = result.failure();
    System.out.printf("[evidence] %s handshakeCompleted=%s clientCertificateSent=%s protocol=%s status=%s body=%s "
        + "connectionDispatches=%s failure=%s%n",
      scenario, result.handshakeCompleted(), result.clientCertificateSent(), result.protocol(), result.status(),
      result.status() == null || result.status() == 200 ? null : result.body(), requestLog.dispatches,
      failure == null ? null : failure.getClass().getName() + ": " + failure.getMessage());
    return result;
  }

  @TestConfiguration
  static class G2TestConfiguration {

    @Bean
    RequestLog requestLog() {
      return new RequestLog();
    }

    @Bean
    AsyncProbeController asyncProbeController() {
      return new AsyncProbeController();
    }

    // 등록 키 대조보다 먼저, 모든 디스패치에서 실행된다. 응답을 쓰기 전에 기록하므로 클라이언트가 응답을 받았을 때
    // 기록이 끝나 있다.
    @Bean
    FilterRegistrationBean<Filter> requestLoggingFilter(RequestLog log) {
      Filter filter = (request, response, chain) -> {
        log.dispatches.add(request.getDispatcherType());
        if (request.getDispatcherType() == DispatcherType.REQUEST) {
          log.remotePorts.add(request.getRemotePort());
        }
        chain.doFilter(request, response);
      };
      FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(filter);
      registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
      registration.setDispatcherTypes(EnumSet.allOf(DispatcherType.class));
      return registration;
    }
  }

  static class RequestLog {
    final List<DispatcherType> dispatches = new CopyOnWriteArrayList<>();
    final List<Integer> remotePorts = new CopyOnWriteArrayList<>();

    void clear() {
      dispatches.clear();
      remotePorts.clear();
    }
  }

  /** 테스트 전용 비동기 엔드포인트. 비동기 작업이 끝나기 직전에 beforeCompletion을 실행한다. */
  @RestController
  static class AsyncProbeController {

    static final String RESULT = "async-completed";

    final AtomicReference<Runnable> beforeCompletion = new AtomicReference<>(() -> {
    });
    final AtomicInteger completions = new AtomicInteger();

    @GetMapping(ASYNC_PATH)
    Callable<String> probe() {
      return () -> {
        beforeCompletion.get().run();
        completions.incrementAndGet();
        return RESULT;
      };
    }
  }
}
