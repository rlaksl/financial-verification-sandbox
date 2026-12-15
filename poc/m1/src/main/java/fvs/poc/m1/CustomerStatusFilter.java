package fvs.poc.m1;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 요청마다 클라이언트 인증서의 주체 DN으로 고객사를 찾고, 등록되지 않았거나 비활성이면 거부한다 (SC-G1A-06·07).
 *
 * <p>TLS 단계의 CA·유효기간·폐기 확인을 대신하지 않고 그 뒤에 더하는 확인이다. 주체 DN은 RFC 2253 문자열로
 * 완전 일치 비교한다 (SRC-09). 403과 본문의 거부 사유는 관찰을 위한 실험용 응답이며 API 오류 형식의 결정이
 * 아니다.
 */
@Component
class CustomerStatusFilter extends OncePerRequestFilter {

  private final CustomerRegistry customers;

  CustomerStatusFilter(CustomerRegistry customers) {
    this.customers = customers;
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

  private String rejection(HttpServletRequest request) {
    if (!(request.getAttribute(ClientCertificateController.CERTIFICATE_ATTRIBUTE) instanceof X509Certificate[] chain)
      || chain.length == 0) {
      return "no-certificate";
    }
    Optional<CustomerRegistry.Customer> customer =
      customers.findBySubjectDn(chain[0].getSubjectX500Principal().getName());
    if (customer.isEmpty()) {
      return "unregistered";
    }
    if (!customer.get().active()) {
      return "inactive";
    }
    return null;
  }
}
