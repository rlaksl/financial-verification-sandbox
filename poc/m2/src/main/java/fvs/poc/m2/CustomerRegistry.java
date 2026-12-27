package fvs.poc.m2;

import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * 고객사 상태의 최소 PoC 구성 (M-2). 고객사마다 등록 공개키와 활성 여부를 둔다.
 *
 * <p>메모리에만 두는 PoC 실험 구성이다. 공개키 등록 방식은 D-X84(G2 범위)를 따르고, 애플리케이션 수준 상태 확인의
 * 범위(T-27)는 미정이다. 관리 API는 없고 테스트가 직접 바꾼다. 공개키는 D-X75에 따라 EC P-256만 등록한다.
 */
@Component
class CustomerRegistry {

  private static final ECParameterSpec P256 = p256();

  /** @param publicKey 공개키의 X.509 SubjectPublicKeyInfo 인코딩. 제거했으면 null */
  record Customer(String id, byte[] publicKey, boolean active) {
  }

  private final Map<String, Customer> customers = new ConcurrentHashMap<>();

  /** 고객사를 활성 상태로 등록한다. 같은 id가 있으면 바꾼다. */
  void register(String id, PublicKey publicKey) {
    if (!isP256(publicKey)) {
      throw new IllegalArgumentException("only EC P-256 public keys can be registered (D-X75)");
    }
    findByKey(publicKey).filter(other -> !other.id().equals(id)).ifPresent(other -> {
      throw new IllegalArgumentException("public key is already registered to another customer");
    });
    customers.put(id, new Customer(id, publicKey.getEncoded(), true));
  }

  void deactivate(String id) {
    customers.computeIfPresent(id, (key, customer) -> new Customer(key, customer.publicKey(), false));
  }

  /** 등록 공개키를 지운다 (SC-G1A-05·07의 M-2 폐기 방식). */
  void removeKey(String id) {
    customers.computeIfPresent(id, (key, customer) -> new Customer(key, null, customer.active()));
  }

  /** 공개키 인코딩을 바이트 단위로 비교한다 (SRC-10과 같은 기준). */
  Optional<Customer> findByKey(PublicKey publicKey) {
    byte[] encoded = publicKey.getEncoded();
    return customers.values().stream()
      .filter(customer -> customer.publicKey() != null && MessageDigest.isEqual(customer.publicKey(), encoded))
      .findFirst();
  }

  private static boolean isP256(PublicKey publicKey) {
    if (!(publicKey instanceof ECPublicKey ecKey)) {
      return false;
    }
    ECParameterSpec params = ecKey.getParams();
    return params.getCurve().equals(P256.getCurve())
      && params.getGenerator().equals(P256.getGenerator())
      && params.getOrder().equals(P256.getOrder())
      && params.getCofactor() == P256.getCofactor();
  }

  private static ECParameterSpec p256() {
    try {
      AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
      parameters.init(new ECGenParameterSpec("secp256r1"));
      return parameters.getParameterSpec(ECParameterSpec.class);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("EC P-256 parameters are not available", e);
    }
  }
}
