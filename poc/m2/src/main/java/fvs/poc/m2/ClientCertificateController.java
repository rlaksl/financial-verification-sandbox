package fvs.poc.m2;

import jakarta.servlet.http.HttpServletRequest;
import java.security.cert.X509Certificate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 등록 키 대조를 통과한 클라이언트 인증서를 애플리케이션이 취득하는지 확인하는 PoC 엔드포인트 (SC-G1A-01).
 */
@RestController
class ClientCertificateController {

  // Tomcat이 클라이언트 인증서 체인을 넣는 서블릿 요청 속성 (SRC-08, SRC-47)
  static final String CERTIFICATE_ATTRIBUTE = "jakarta.servlet.request.X509Certificate";

  @GetMapping("/client-certificate")
  ResponseEntity<String> current(HttpServletRequest request) {
    if (!(request.getAttribute(CERTIFICATE_ATTRIBUTE) instanceof X509Certificate[] chain)
      || chain.length == 0) {
      return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
    }
    return ResponseEntity.ok(chain[0].getSubjectX500Principal().getName());
  }
}
