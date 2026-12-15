package fvs.poc.m1;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.security.cert.X509Certificate;
import javax.security.auth.x500.X500Principal;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class CustomerStatusFilterTest {

  private static final String DN = "CN=client-1,O=FVS PoC Customer";

  private final CustomerRegistry customers = new CustomerRegistry();
  private final CustomerStatusFilter filter = new CustomerStatusFilter(customers);

  @Test
  void activeRegisteredCustomer_passes() throws Exception {
    customers.register("customer-1", DN);

    MockFilterChain chain = new MockFilterChain();
    filter.doFilter(requestWith(DN), new MockHttpServletResponse(), chain);

    assertThat(chain.getRequest()).isNotNull();
  }

  @Test
  void requestWithoutCertificate_isRejected() throws Exception {
    customers.register("customer-1", DN);

    assertRejected(new MockHttpServletRequest(), "no-certificate");
  }

  @Test
  void emptyCertificateChain_isRejected() throws Exception {
    customers.register("customer-1", DN);
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.setAttribute(ClientCertificateController.CERTIFICATE_ATTRIBUTE, new X509Certificate[0]);

    assertRejected(request, "no-certificate");
  }

  @Test
  void unregisteredSubjectDn_isRejected() throws Exception {
    customers.register("customer-1", "CN=client-2,O=FVS PoC Customer");

    assertRejected(requestWith(DN), "unregistered");
  }

  @Test
  void removedSubjectDn_isRejected() throws Exception {
    customers.register("customer-1", DN);
    customers.removeSubjectDn("customer-1");

    assertRejected(requestWith(DN), "unregistered");
  }

  @Test
  void inactiveCustomer_isRejected() throws Exception {
    customers.register("customer-1", DN);
    customers.deactivate("customer-1");

    assertRejected(requestWith(DN), "inactive");
  }

  @Test
  void subjectDnOfAnotherCustomer_cannotBeRegistered() {
    customers.register("customer-1", DN);

    assertThatThrownBy(() -> customers.register("customer-2", DN)).isInstanceOf(IllegalArgumentException.class);
  }

  private void assertRejected(MockHttpServletRequest request, String reason) throws Exception {
    MockHttpServletResponse response = new MockHttpServletResponse();
    MockFilterChain chain = new MockFilterChain();

    filter.doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(403);
    assertThat(response.getContentAsString()).isEqualTo(reason);
    assertThat(chain.getRequest()).as("request must not reach the controller").isNull();
  }

  private static MockHttpServletRequest requestWith(String subjectDn) {
    X509Certificate certificate = mock(X509Certificate.class);
    when(certificate.getSubjectX500Principal()).thenReturn(new X500Principal(subjectDn));
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.setAttribute(ClientCertificateController.CERTIFICATE_ATTRIBUTE, new X509Certificate[] {certificate});
    return request;
  }
}
