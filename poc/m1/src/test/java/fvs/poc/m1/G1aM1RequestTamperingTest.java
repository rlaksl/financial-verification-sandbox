package fvs.poc.m1;

import static org.assertj.core.api.Assertions.assertThat;

import fvs.poc.m1.G1aM1ScenarioTest.RequestCounter;
import fvs.poc.scenarios.TestPki;
import fvs.poc.scenarios.TlsRecordTamperingRelay;
import fvs.poc.scenarios.TlsTerminatingTamperingProxy;
import fvs.poc.scenarios.TlsTerminatingTamperingProxy.Part;
import fvs.poc.scenarios.TlsTerminatingTamperingProxy.Rewrite;
import fvs.poc.scenarios.TlsTestClient;
import jakarta.servlet.Filter;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import org.apache.catalina.connector.Connector;
import org.apache.coyote.AbstractProtocol;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;
import org.mockito.invocation.Invocation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * G1-a SC-G1A-09·10 (M-1, 보호 API). 토큰 엔드포인트 부분은 이 PoC에 토큰 엔드포인트가 없어 실행하지 않는다.
 *
 * <p>SC-G1A-09는 TLS 레코드를 변조·삽입하는 TCP 중계를, SC-G1A-10은 TLS를 종료하고 평문을 바꾸는 테스트용 변조
 * 프록시를 거친다. 애플리케이션 도달과 서버가 실제로 받은 값(쿼리, Idempotency-Key, 본문)은 인증 필터보다 먼저
 * 실행되는 테스트 필터에서, 업무 처리 도달은 보호 API 메서드의 호출 인자로 본다. 평문 전달 구성을 위해 이 테스트에만
 * 루프백 주소의 HTTP 커넥터를 더한다(기본 설정에는 없다).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(G1aM1ScenarioTest.RequestCounterConfiguration.class)
class G1aM1RequestTamperingTest {

  private static final String HOST = "localhost";
  private static final String CLIENT_DN = "CN=client-1,O=FVS PoC Customer";
  private static final String CUSTOMER_ID = "customer-1";
  // 프록시가 애플리케이션에 다시 연결할 때 쓰는 자기 인증서. 고객사 CA가 발급했지만 고객사로 등록되지 않았다.
  private static final String PROXY_DN = "CN=sandbox-proxy,O=FVS PoC Sandbox";

  @TempDir
  static Path pkiDir;

  static TestPki pki;
  static Path server;
  static Path serverTrust;
  static Path validClient;
  static Path proxyClient;

  @LocalServerPort
  int port;

  @Autowired
  RequestCounter requestCounter;

  @Autowired
  CustomerRegistry customers;

  @Autowired
  ReceivedRequests received;

  @Autowired
  ServletWebServerApplicationContext context;

  @MockitoSpyBean
  OperationController operations;

  @DynamicPropertySource
  static void tlsProperties(DynamicPropertyRegistry registry) {
    pki = new TestPki(pkiDir);
    server = pki.selfSigned("server", "CN=localhost,O=FVS PoC", "san=dns:localhost,ip:127.0.0.1", "eku=serverAuth");
    Path clientCa = pki.selfSigned("client-ca", "CN=FVS PoC Client CA", "bc:c=ca:true", "ku:c=keyCertSign,cRLSign");
    Path serverClientCaTrust = pki.trustStore("server-trust", clientCa);
    serverTrust = pki.trustStore("client-trust", server);

    String[] leaf = {"ku:c=digitalSignature", "eku=clientAuth"};
    validClient = pki.issue(clientCa, "client-valid", CLIENT_DN, null, 1, leaf);
    proxyClient = pki.issue(clientCa, "proxy-client", PROXY_DN, null, 1, leaf);
    Path clientCaCrl = pki.crl(clientCa, "client-ca");

    registry.add("spring.ssl.bundle.jks.m1.keystore.location", () -> server.toUri().toString());
    registry.add("spring.ssl.bundle.jks.m1.keystore.password", pki::password);
    registry.add("spring.ssl.bundle.jks.m1.keystore.type", () -> "PKCS12");
    registry.add("spring.ssl.bundle.jks.m1.truststore.location", () -> serverClientCaTrust.toUri().toString());
    registry.add("spring.ssl.bundle.jks.m1.truststore.password", pki::password);
    registry.add("spring.ssl.bundle.jks.m1.truststore.type", () -> "PKCS12");
    registry.add("fvs.poc.m1.crl-file", () -> clientCaCrl.toString());
  }

  @BeforeEach
  void reset() {
    requestCounter.count.set(0);
    requestCounter.remotePorts.clear();
    received.requests.clear();
    customers.register(CUSTOMER_ID, CLIENT_DN);
  }

  @ParameterizedTest(name = "SC-G1A-09 {0}")
  @EnumSource(TlsRecordTamperingRelay.Action.class)
  void scG1a09_tamperedTlsRecord_closesConnectionBeforeApplication(TlsRecordTamperingRelay.Action action) {
    try (TlsRecordTamperingRelay relay = new TlsRecordTamperingRelay(HOST, port)) {
      List<TlsTestClient.Result> results = TlsTestClient.send(pki.sslContext(validClient, serverTrust), HOST,
        relay.port(), List.of(operation("op-1"), operation("op-2")), index -> {
          if (index == 1) {
            relay.arm(action);
          }
        });
      for (int i = 0; i < results.size(); i++) {
        evidence("SC-G1A-09 " + action + " request-" + (i + 1), results.get(i));
      }
      System.out.printf("[evidence] SC-G1A-09 %s applied=%s requestsReachingFilter=%d received=%s handler=%s%n",
        action, relay.applied(), requestCounter.count.get(), received.requests, handlerCalls());

      assertThat(results).hasSize(2);
      assertThat(results.get(0).status()).as("control request on the same connection").isEqualTo(200);
      // 변조·삽입이 두 번째 요청을 담은 레코드에 한 번 적용됐다. 두 요청의 HTTP 바이트 수가 다르므로, 대상 레코드와
      // 직전 레코드의 길이에서 각 요청 길이를 뺀 레코드 오버헤드가 같으면 대상은 두 번째 요청, 직전은 첫 요청의 레코드다.
      assertThat(results.get(1).requestBytes()).isNotEqualTo(results.get(0).requestBytes());
      assertThat(relay.applied()).singleElement().satisfies(applied -> {
        assertThat(applied.action()).isEqualTo(action);
        assertThat(applied.contentType()).isEqualTo(23);
        assertThat(applied.length() - results.get(1).requestBytes())
          .isEqualTo(applied.previousLength() - results.get(0).requestBytes())
          .isPositive();
      });
      // 연결 종료. 기대 alert는 TLS 1.3에서 관찰한 JSSE 동작이다 (서버가 보낸 alert).
      assertThat(results.get(1).protocol()).isEqualTo("TLSv1.3");
      assertThat(results.get(1).status()).isNull();
      assertThat(results.get(1).failure()).isInstanceOf(SSLException.class)
        .hasMessageContaining("Received fatal alert: bad_record_mac");
      // 변조된 요청은 애플리케이션의 첫 필터(인증 앞)와 보호 API에 도달하지 않았다.
      assertThat(requestCounter.count.get()).isEqualTo(1);
      assertThat(received.requests).containsExactly(Tampering.NONE.expected);
      assertThat(handlerCalls()).containsExactly(
        "[{channel=api}, key-0001, OperationRequest[operationId=op-1, content=transfer-100]]");
    }
  }

  // 프록시가 자기 인증서로 다시 연결하면 애플리케이션은 그 인증서의 주체 DN으로 고객사를 찾는다. 변조하지 않은 대조
  // 요청도 같은 사유로 거부되므로, 이 거부는 인증 실패이며 변조 탐지가 아니다 (무결성 결과는 관찰할 수 없음).
  @ParameterizedTest(name = "SC-G1A-10 re-encrypt {0}")
  @EnumSource(Tampering.class)
  void scG1a10_reencryptingProxy_isRejectedAtAuthenticationWithOrWithoutTampering(Tampering tampering) {
    proxied("SC-G1A-10 re-encrypt", tampering, pki.sslContext(proxyClient, serverTrust), port, "unregistered");
  }

  // 평문 커넥터로 받은 요청에는 클라이언트 인증서가 없다. 대조 요청도 같은 사유로 거부된다.
  @ParameterizedTest(name = "SC-G1A-10 plaintext {0}")
  @EnumSource(Tampering.class)
  void scG1a10_plaintextProxy_isRejectedAtAuthenticationWithOrWithoutTampering(Tampering tampering) {
    System.out.printf("[evidence] SC-G1A-10 plaintext connector port=%d%n", plaintextPort());
    proxied("SC-G1A-10 plaintext", tampering, null, plaintextPort(), "no-certificate");
  }

  private void proxied(String scenario, Tampering tampering, SSLContext upstream, int targetPort,
    String expectedRejection) {
    try (TlsTerminatingTamperingProxy proxy =
      new TlsTerminatingTamperingProxy(pki.serverSslContext(server), HOST, targetPort, upstream)) {
      proxy.rewriteNext(tampering.rewrite);
      TlsTestClient.Result result = TlsTestClient.send(pki.sslContext(validClient, serverTrust), HOST, proxy.port(),
        List.of(operation("op-1")), index -> {
        }).getFirst();
      evidence(scenario + " " + tampering, result);
      System.out.printf("[evidence] %s %s forwarded=%s requestsReachingFilter=%d received=%s handler=%s%n",
        scenario, tampering, proxy.forwarded(), requestCounter.count.get(), received.requests, handlerCalls());

      // 프록시가 요청 하나를 애플리케이션에 전달했고, 변조 경우에는 변조를 적용했다.
      assertThat(proxy.forwarded()).singleElement().satisfies(forwarded -> {
        assertThat(forwarded.rewrite()).isEqualTo(tampering.rewrite);
        assertThat(forwarded.upstreamFailure()).isNull();
      });
      // 프록시의 기록과 별개로, 애플리케이션이 실제로 받은 값이 변조된 값(대조는 원래 값)인지 확인한다.
      assertThat(received.requests).as("values the application actually received").containsExactly(tampering.expected);
      assertThat(result.clientCertificateSent()).as("the proxy does not request the customer certificate").isFalse();
      // 인증 결과: 애플리케이션에 도달해 인증 단계에서 거부됐다. 수신값: 보호 API는 요청을 받지 않았다.
      assertThat(requestCounter.count.get()).isEqualTo(1);
      assertThat(result.status()).isEqualTo(403);
      assertThat(result.body()).isEqualTo(expectedRejection);
      assertThat(handlerCalls()).isEmpty();
    }
  }

  // 테스트 도구 확인 (시나리오 아님): 요청을 보내지 않고 멈춘 연결이 남아 있어도 close()가 그 소켓과 작업 스레드를
  // 정리한다. 테스트가 중간에 실패해 try-with-resources로 닫히는 경우와 같다.
  @Test
  void tamperingProxyClose_releasesBlockedConnectionAndWorker() throws Exception {
    TlsTerminatingTamperingProxy proxy =
      new TlsTerminatingTamperingProxy(pki.serverSslContext(server), HOST, plaintextPort(), null);
    try (Socket idle = new Socket(InetAddress.getLoopbackAddress(), proxy.port())) {
      long deadline = System.nanoTime() + 5_000_000_000L;
      while (proxy.openSockets() == 0 && System.nanoTime() < deadline) {
        Thread.sleep(10);
      }
      assertThat(proxy.openSockets()).as("the proxy accepted the idle connection").isEqualTo(1);

      long started = System.nanoTime();
      proxy.close();
      long closeMillis = (System.nanoTime() - started) / 1_000_000;
      System.out.printf("[evidence] proxy close: workerAlive=%s openSockets=%d closeMillis=%d%n",
        proxy.workerAlive(), proxy.openSockets(), closeMillis);

      assertThat(proxy.workerAlive()).isFalse();
      assertThat(proxy.openSockets()).isZero();
      assertThat(requestCounter.count.get()).isZero();
    }
  }

  // 테스트 구성 확인 (시나리오 아님): 테스트 전용 평문 커넥터의 주소 설정이 루프백인지 단언한다. 설정값만 확인하며,
  // 실제 바인딩은 테스트 실행 중 netstat으로 관찰했다(g1-a.md 3.4절).
  @Test
  void plaintextConnector_isConfiguredWithLoopbackAddress() {
    InetAddress address = ((AbstractProtocol<?>) plaintextConnector().getProtocolHandler()).getAddress();
    System.out.printf("[evidence] plaintext connector configured address=%s%n", address);

    assertThat(address).isNotNull();
    assertThat(address.isLoopbackAddress()).isTrue();
  }

  // expected: 애플리케이션이 받아야 하는 op-1 요청의 값. 변조 경우에는 변조된 값이다.
  enum Tampering {
    NONE(null, new Received("channel=api", "key-0001", body("op-1", "transfer-100"))),
    BODY(new Rewrite(Part.BODY, "transfer-100", "transfer-999"),
      new Received("channel=api", "key-0001", body("op-1", "transfer-999"))),
    QUERY(new Rewrite(Part.TARGET, "channel=api", "channel=xyz"),
      new Received("channel=xyz", "key-0001", body("op-1", "transfer-100"))),
    HEADER(new Rewrite(Part.HEADER, "key-0001", "key-9999"),
      new Received("channel=api", "key-9999", body("op-1", "transfer-100")));

    final Rewrite rewrite;
    final Received expected;

    Tampering(Rewrite rewrite, Received expected) {
      this.rewrite = rewrite;
      this.expected = expected;
    }
  }

  private static TlsTestClient.Request operation(String operationId) {
    return new TlsTestClient.Request("POST", "/operations?channel=api",
      Map.of("Content-Type", "application/json", "Idempotency-Key", "key-0001"),
      body(operationId, "transfer-100").getBytes(StandardCharsets.UTF_8));
  }

  private static String body(String operationId, String content) {
    return "{\"operationId\":\"" + operationId + "\",\"content\":\"" + content + "\"}";
  }

  // 보호 API 메서드가 실제로 받은 인자 (쿼리, Idempotency-Key, 본문)
  private List<String> handlerCalls() {
    return Mockito.mockingDetails(operations).getInvocations().stream()
      .map(Invocation::getArguments)
      .map(Arrays::toString)
      .toList();
  }

  private int plaintextPort() {
    return plaintextConnector().getLocalPort();
  }

  private Connector plaintextConnector() {
    return Arrays.stream(((TomcatWebServer) context.getWebServer()).getTomcat().getService().findConnectors())
      .filter(connector -> "http".equals(connector.getScheme()))
      .findFirst()
      .orElseThrow();
  }

  private static TlsTestClient.Result evidence(String scenario, TlsTestClient.Result result) {
    IOException failure = result.failure();
    System.out.printf("[evidence] %s handshakeCompleted=%s clientCertificateSent=%s protocol=%s status=%s body=%s"
        + " requestBytes=%d failure=%s%n",
      scenario, result.handshakeCompleted(), result.clientCertificateSent(), result.protocol(), result.status(),
      result.body(), result.requestBytes(),
      failure == null ? null : failure.getClass().getName() + ": " + failure.getMessage());
    return result;
  }

  @TestConfiguration
  static class PlaintextConnectorConfiguration {

    // SC-G1A-10 평문 전달 구성 전용. 기본 애플리케이션 설정에는 평문 커넥터가 없다 (D-X74).
    // 테스트 프록시만 접속하므로 루프백 주소에만 바인딩한다.
    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> plaintextConnector() {
      return factory -> {
        Connector connector = new Connector();
        connector.setPort(0);
        connector.setProperty("address", InetAddress.getLoopbackAddress().getHostAddress());
        factory.addAdditionalConnectors(connector);
      };
    }

    @Bean
    ReceivedRequests receivedRequests() {
      return new ReceivedRequests();
    }

    // 서버가 실제로 받은 값을 인증 필터보다 먼저 기록한다. 본문은 읽은 뒤 뒤의 필터와 보호 API가 다시 읽을 수 있게
    // 넘긴다.
    @Bean
    FilterRegistrationBean<Filter> receivedRequestRecorder(ReceivedRequests received) {
      Filter filter = (request, response, chain) -> {
        HttpServletRequest http = (HttpServletRequest) request;
        byte[] body = http.getInputStream().readAllBytes();
        received.requests.add(new Received(http.getQueryString(), http.getHeader("Idempotency-Key"),
          new String(body, StandardCharsets.UTF_8)));
        chain.doFilter(new CachedBodyRequest(http, body), response);
      };
      FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(filter);
      registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
      return registration;
    }
  }

  record Received(String query, String idempotencyKey, String body) {
  }

  static class ReceivedRequests {
    final List<Received> requests = new CopyOnWriteArrayList<>();
  }

  private static final class CachedBodyRequest extends HttpServletRequestWrapper {

    private final byte[] body;

    CachedBodyRequest(HttpServletRequest request, byte[] body) {
      super(request);
      this.body = body;
    }

    @Override
    public ServletInputStream getInputStream() {
      ByteArrayInputStream in = new ByteArrayInputStream(body);
      return new ServletInputStream() {
        @Override
        public int read() {
          return in.read();
        }

        @Override
        public boolean isFinished() {
          return in.available() == 0;
        }

        @Override
        public boolean isReady() {
          return true;
        }

        @Override
        public void setReadListener(ReadListener listener) {
          throw new UnsupportedOperationException();
        }
      };
    }
  }
}
