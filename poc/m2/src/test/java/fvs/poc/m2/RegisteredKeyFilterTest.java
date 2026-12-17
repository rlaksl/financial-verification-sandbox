package fvs.poc.m2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import javax.security.auth.x500.X500Principal;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * M-2 필터와 레지스트리의 실패 경로. 인증서는 mock이며 공개키만 실제 키다.
 */
class RegisteredKeyFilterTest {

  private static final X500Principal DN = new X500Principal("CN=client-1,O=FVS PoC Customer");
  private static final Instant NOT_BEFORE = Instant.parse("2026-12-16T00:00:00Z");
  private static final Instant NOT_AFTER = Instant.parse("2026-12-18T00:00:00Z");

  private final CustomerRegistry customers = new CustomerRegistry();
  private final PublicKey registeredKey = ecKey("secp256r1");

  @Test
  void activeCustomerWithRegisteredKey_passes() throws Exception {
    customers.register("customer-1", registeredKey);

    MockFilterChain chain = new MockFilterChain();
    filterAt(NOT_BEFORE.plusSeconds(60)).doFilter(requestWith(certificate(DN, registeredKey)),
      new MockHttpServletResponse(), chain);

    assertThat(chain.getRequest()).isNotNull();
  }

  @Test
  void requestWithoutCertificate_isRejected() throws Exception {
    customers.register("customer-1", registeredKey);

    assertRejected(filterAt(NOT_BEFORE), new MockHttpServletRequest(), "no-certificate");
  }

  @Test
  void emptyCertificateChain_isRejected() throws Exception {
    customers.register("customer-1", registeredKey);
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.setAttribute(ClientCertificateController.CERTIFICATE_ATTRIBUTE, new X509Certificate[0]);

    assertRejected(filterAt(NOT_BEFORE), request, "no-certificate");
  }

  // SC-G2-04와 같은 경우: 키가 등록돼 있어도 발급자와 주체가 다르면 거부한다.
  @Test
  void issuerDifferentFromSubject_isRejectedEvenIfKeyIsRegistered() throws Exception {
    customers.register("customer-1", registeredKey);
    X509Certificate certificate = certificate(DN, registeredKey);
    when(certificate.getIssuerX500Principal()).thenReturn(new X500Principal("CN=FVS PoC Client CA"));

    assertRejected(filterAt(NOT_BEFORE), requestWith(certificate), "not-self-issued");
  }

  @Test
  void beforeNotBefore_isRejected() throws Exception {
    customers.register("customer-1", registeredKey);

    assertRejected(filterAt(NOT_BEFORE.minusSeconds(1)), requestWith(certificate(DN, registeredKey)),
      "outside-validity");
  }

  @Test
  void afterNotAfter_isRejected() throws Exception {
    customers.register("customer-1", registeredKey);

    assertRejected(filterAt(NOT_AFTER.plusSeconds(1)), requestWith(certificate(DN, registeredKey)),
      "outside-validity");
  }

  // RFC 5280 4.1.2.5: notBefore와 notAfter 시각은 유효기간에 포함된다.
  @Test
  void validityBoundaries_areIncluded() throws Exception {
    customers.register("customer-1", registeredKey);

    for (Instant now : new Instant[] {NOT_BEFORE, NOT_AFTER}) {
      MockFilterChain chain = new MockFilterChain();
      filterAt(now).doFilter(requestWith(certificate(DN, registeredKey)), new MockHttpServletResponse(), chain);
      assertThat(chain.getRequest()).as("at %s", now).isNotNull();
    }
  }

  @Test
  void sameSubjectWithUnregisteredKey_isRejected() throws Exception {
    customers.register("customer-1", registeredKey);

    assertRejected(filterAt(NOT_BEFORE), requestWith(certificate(DN, ecKey("secp256r1"))), "unregistered");
  }

  @Test
  void removedKey_isRejected() throws Exception {
    customers.register("customer-1", registeredKey);
    customers.removeKey("customer-1");

    assertRejected(filterAt(NOT_BEFORE), requestWith(certificate(DN, registeredKey)), "unregistered");
  }

  @Test
  void inactiveCustomer_isRejected() throws Exception {
    customers.register("customer-1", registeredKey);
    customers.deactivate("customer-1");

    assertRejected(filterAt(NOT_BEFORE), requestWith(certificate(DN, registeredKey)), "inactive");
  }

  // 오류 처리 디스패치도 이 필터를 거친다 (인증 필터 우회 경로).
  // OncePerRequestFilter는 오류 요청 URI 속성으로 ERROR 디스패치를 판단하므로(SRC-58) 컨테이너처럼 함께 설정한다.
  @Test
  void errorDispatch_isFiltered() throws Exception {
    customers.register("customer-1", registeredKey);
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.setDispatcherType(DispatcherType.ERROR);
    request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/client-certificate");

    assertRejected(filterAt(NOT_BEFORE), request, "no-certificate");
  }

  @Test
  void asyncAndErrorDispatches_areNotSkipped() {
    RegisteredKeyFilter filter = filterAt(NOT_BEFORE);

    assertThat(filter.shouldNotFilterAsyncDispatch()).isFalse();
    assertThat(filter.shouldNotFilterErrorDispatch()).isFalse();
  }

  // D-X75: EC P-256 외의 키는 등록하지 않는다.
  @Test
  void keysOtherThanP256_cannotBeRegistered() throws Exception {
    KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
    rsa.initialize(3072);

    assertThatThrownBy(() -> customers.register("customer-1", rsa.generateKeyPair().getPublic()))
      .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> customers.register("customer-1", ecKey("secp384r1")))
      .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void keyOfAnotherCustomer_cannotBeRegistered() {
    customers.register("customer-1", registeredKey);

    assertThatThrownBy(() -> customers.register("customer-2", registeredKey))
      .isInstanceOf(IllegalArgumentException.class);
  }

  private RegisteredKeyFilter filterAt(Instant now) {
    return new RegisteredKeyFilter(customers, Clock.fixed(now, ZoneOffset.UTC));
  }

  private static void assertRejected(RegisteredKeyFilter filter, MockHttpServletRequest request, String reason)
    throws Exception {
    MockHttpServletResponse response = new MockHttpServletResponse();
    MockFilterChain chain = new MockFilterChain();

    filter.doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(403);
    assertThat(response.getContentAsString()).isEqualTo(reason);
    assertThat(chain.getRequest()).as("request must not reach the controller").isNull();
  }

  private static X509Certificate certificate(X500Principal subject, PublicKey key) {
    X509Certificate certificate = mock(X509Certificate.class);
    when(certificate.getSubjectX500Principal()).thenReturn(subject);
    when(certificate.getIssuerX500Principal()).thenReturn(subject);
    when(certificate.getNotBefore()).thenReturn(Date.from(NOT_BEFORE));
    when(certificate.getNotAfter()).thenReturn(Date.from(NOT_AFTER));
    when(certificate.getPublicKey()).thenReturn(key);
    return certificate;
  }

  private static MockHttpServletRequest requestWith(X509Certificate certificate) {
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.setAttribute(ClientCertificateController.CERTIFICATE_ATTRIBUTE, new X509Certificate[] {certificate});
    return request;
  }

  private static PublicKey ecKey(String curve) {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
      generator.initialize(new ECGenParameterSpec(curve));
      return generator.generateKeyPair().getPublic();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
