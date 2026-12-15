package fvs.poc.m1;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * 고객사 상태의 최소 PoC 구성 (SC-G1A-06·07). 고객사마다 등록 주체 DN(M-1, tls_client_auth)과 활성 여부를 둔다.
 *
 * <p>요청마다 이 상태를 확인하는 것은 PoC 실험 구성이며, 애플리케이션 수준 상태 확인의 범위는 미정이다 (T-27).
 * 메모리에만 두고 관리 API는 없다. 테스트가 직접 바꾼다.
 */
@Component
class CustomerRegistry {

  record Customer(String id, String subjectDn, boolean active) {
  }

  private final Map<String, Customer> customers = new ConcurrentHashMap<>();

  /** 고객사를 활성 상태로 등록한다. 같은 id가 있으면 바꾼다. */
  void register(String id, String subjectDn) {
    findBySubjectDn(subjectDn).filter(other -> !other.id().equals(id)).ifPresent(other -> {
      throw new IllegalArgumentException("subject DN is already registered to another customer");
    });
    customers.put(id, new Customer(id, subjectDn, true));
  }

  void deactivate(String id) {
    customers.computeIfPresent(id, (key, customer) -> new Customer(key, customer.subjectDn(), false));
  }

  /** 애플리케이션에 등록된 주체 DN을 지운다. CA의 인증서 폐기(CRL)와는 별개다. */
  void removeSubjectDn(String id) {
    customers.computeIfPresent(id, (key, customer) -> new Customer(key, null, customer.active()));
  }

  Optional<Customer> findBySubjectDn(String subjectDn) {
    return customers.values().stream()
      .filter(customer -> subjectDn.equals(customer.subjectDn()))
      .findFirst();
  }
}
