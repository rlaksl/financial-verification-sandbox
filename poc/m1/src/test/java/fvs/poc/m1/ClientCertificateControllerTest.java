package fvs.poc.m1;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.cert.X509Certificate;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class ClientCertificateControllerTest {

  private final ClientCertificateController controller = new ClientCertificateController();

  @Test
  void requestWithoutCertificate_isUnauthorized() {
    assertThat(controller.current(new MockHttpServletRequest()).getStatusCode().value()).isEqualTo(401);
  }

  @Test
  void emptyCertificateChain_isUnauthorized() {
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.setAttribute(ClientCertificateController.CERTIFICATE_ATTRIBUTE, new X509Certificate[0]);

    assertThat(controller.current(request).getStatusCode().value()).isEqualTo(401);
  }
}
