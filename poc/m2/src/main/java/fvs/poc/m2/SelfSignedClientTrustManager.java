package fvs.poc.m2;

import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import javax.net.ssl.X509TrustManager;

/**
 * M-2 전용 신뢰 관리자. 클라이언트 인증서 체인을 CA로 검증하지 않고, 인증 판단은 {@link RegisteredKeyFilter}가
 * 등록 공개키와 대조해 내린다 (RFC 8705 2.2절, plan.md 5.1 M-2).
 *
 * <p>JSSE 기본 신뢰 관리자를 대신하면서 TLS 단계에서 빠지는 검증: PKIX 경로·CA 검증, 유효기간, 폐기 확인,
 * KeyUsage(digitalSignature)·EKU(clientAuth) 확인. 유효기간은 필터가 확인하고, 나머지는 M-2에서 확인하지 않는다.
 *
 * <p>JSSE가 계속 하는 검증: 인증서 공개키로 CertificateVerify 서명 검증(개인키 소유 증명), CertificateVerify 없이
 * Finished를 보내면 거부, 인증서가 없으면 {@code certificate_required}(Tomcat {@code required}). 이 클래스는 일부러
 * {@link javax.net.ssl.X509ExtendedTrustManager}가 아니다. JSSE는 일반 X509TrustManager를 래퍼로 감싸 체인의
 * 알고리즘 제약을 확인하고, X509ExtendedTrustManager는 감싸지 않는다 (JDK 25.0.5.1 소스 확인, g1-a.md).
 *
 * <p>Tomcat이 {@code trustManagerClassName}으로 인자 없는 공개 생성자를 호출해 만든다.
 */
public final class SelfSignedClientTrustManager implements X509TrustManager {

  public SelfSignedClientTrustManager() {
  }

  @Override
  public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
    if (chain == null || chain.length == 0) {
      throw new CertificateException("no client certificate");
    }
  }

  // 서버 인증서를 검증하는 데 쓰이지 않도록 항상 거부한다.
  @Override
  public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
    throw new CertificateException("this trust manager does not trust server certificates");
  }

  // 서버가 CertificateRequest에 CA 목록을 넣지 않는다.
  @Override
  public X509Certificate[] getAcceptedIssuers() {
    return new X509Certificate[0];
  }
}
