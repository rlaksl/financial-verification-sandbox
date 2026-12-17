package fvs.poc.m2;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * M-2의 고객사 인증. TLS 단계가 CA·유효기간을 검증하지 않으므로({@link SelfSignedClientTrustManager}) 요청마다 이
 * 필터가 인증서를 확인하고, 하나라도 맞지 않으면 403으로 거부한다.
 *
 * <p>확인 순서: 인증서 있음 → 발급자 = 주체(self-issued, SRC-10, SC-G2-04) → 시계 기준 유효기간 → 등록 공개키와
 * 바이트 일치 → 고객사 활성. 인증서 자체의 서명(self-signed)은 확인하지 않는다. RFC 8705 2.2절은 등록 인증서와의
 * 일치만 요구하고, 개인키 소유는 TLS의 CertificateVerify가 증명한다 (g1-a.md). 403과 본문의 거부 사유는 관찰을
 * 위한 실험용 응답이며 API 오류 형식의 결정이 아니다.
 *
 * <p>모든 경로와 모든 디스패치(ERROR·ASYNC 포함)에 적용한다. 다른 애플리케이션 필터보다 먼저 실행한다.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
class RegisteredKeyFilter extends OncePerRequestFilter {

  private final CustomerRegistry customers;
  private final Clock clock;

  RegisteredKeyFilter(CustomerRegistry customers, Clock clock) {
    this.customers = customers;
    this.clock = clock;
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
    throws ServletException, IOException {
    String rejection = rejection(request);
    if (rejection == null) {
      chain.doFilter(request, response);
      return;
    }
    byte[] body = rejection.getBytes(StandardCharsets.US_ASCII);
    response.setStatus(HttpServletResponse.SC_FORBIDDEN);
    response.setContentType("text/plain");
    response.setContentLength(body.length);
    response.getOutputStream().write(body);
  }

  // 기본값은 ERROR·ASYNC 디스패치를 건너뛴다. 이 필터를 거치지 않은 오류 처리 경로가 생기지 않게 모두 적용한다.
  @Override
  protected boolean shouldNotFilterAsyncDispatch() {
    return false;
  }

  @Override
  protected boolean shouldNotFilterErrorDispatch() {
    return false;
  }

  private String rejection(HttpServletRequest request) {
    if (!(request.getAttribute(ClientCertificateController.CERTIFICATE_ATTRIBUTE) instanceof X509Certificate[] chain)
      || chain.length == 0) {
      return "no-certificate";
    }
    X509Certificate certificate = chain[0];
    if (!certificate.getIssuerX500Principal().equals(certificate.getSubjectX500Principal())) {
      return "not-self-issued";
    }
    Instant now = clock.instant();
    if (now.isBefore(certificate.getNotBefore().toInstant()) || now.isAfter(certificate.getNotAfter().toInstant())) {
      return "outside-validity";
    }
    Optional<CustomerRegistry.Customer> customer = customers.findByKey(certificate.getPublicKey());
    if (customer.isEmpty()) {
      return "unregistered";
    }
    if (!customer.get().active()) {
      return "inactive";
    }
    return null;
  }
}
