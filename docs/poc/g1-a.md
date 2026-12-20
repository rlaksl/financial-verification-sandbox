# G1-a 애플리케이션 mTLS 종료 결과

기준일: 2026-12-20

관문 정의와 기대 결과는 [PoC 계획](plan.md) 5.1절, Issue는 #32다. 이 문서는 실행 결과만 기록한다.

## 1. 진행 범위

| 범위 | 상태 |
| --- | --- |
| 선행 확인: SPEC-64·65, 컨테이너의 클라이언트 인증서 설정 | 확인 ([명세·소스 분석 기록](../research/spec-source-analysis.md) 1.8절, 2.9절) |
| PoC 공통 골격 (`poc/`), 테스트 인증서 생성, M-1 리스너 | 구현 |
| M-1의 CRL 폐기 확인, PoC 실험용 고객사 상태 확인 | 구현 (3절) |
| SC-G1A-01 ~ 07 (M-1) | 실행 (2절). SC-G1A-01 ~ 04는 CRL 폐기 확인과 고객사 상태 확인을 더한 구성에서 다시 실행 |
| SC-G1A-08 (M-1) | 판정 (2절). 0-RTT 요청은 실행하지 않았고 핸드셰이크 관찰·소스·명세로 해당 없음으로 판정. 현재 M-1 SunJSSE 구성에 한함 |
| M-2 구성 후보 `optionalNoCA` | 실행으로 확인 (3.3절). 이 Tomcat·JSSE 구성에서는 CA 검증을 생략하지 않아 미채택 |
| M-2 리스너: M-2 전용 신뢰 관리자, 등록 공개키 대조 | 구현 (3.2절) |
| SC-G1A-01 ~ 08 (M-2) | SC-G1A-01·02·04 ~ 07 실행, SC-G1A-03 해당 없음(M-1 구성으로 정의된 시나리오), SC-G1A-08 판정 (2.2절). 기본 검증기 교체의 회귀 확인도 실행 |
| PoC 임시 보호 API(M-1, M-2), 테스트용 변조 중계 2종 | 구현 (3.4절) |
| SC-G1A-09·10 (M-1, M-2) | 보호 API 부분 실행 (2.3절). 토큰 엔드포인트 부분은 토큰 엔드포인트가 없어 미실행 |
| SC-G1A-11·12 | 미실행. 관문 결과를 정리할 때 근거와 후속 관문을 기록한다 |

관문 종합 판정은 하지 않는다. 필수 시나리오 일부만 실행했다.

## 2. 시나리오 판정

### 2.1 M-1

| 시나리오 | 판정 상태 | 관찰 결과 | 테스트 |
| --- | --- | --- | --- |
| SC-G1A-01 | 통과 | TLS 1.3 핸드셰이크 후 HTTP 200. 애플리케이션이 요청 속성에서 취득한 인증서의 주체 DN을 응답했고 테스트가 만든 인증서의 DN과 일치 | `scG1a01_validCertificate_isObtainedByApplication` |
| SC-G1A-02 | 통과 | 거부. 서버가 TLS 핸드셰이크 단계에서 `certificate_required` alert로 연결을 끊었고 애플리케이션 필터에 요청이 도달하지 않음. TLS 1.3에서는 클라이언트의 `startHandshake()`가 먼저 끝나므로 클라이언트는 첫 읽기에서 alert를 받는다 | `scG1a02_noCertificate_isRejectedBeforeApplication` |
| SC-G1A-03 | 통과 | 거부. 클라이언트가 인증서를 보냈고 서버가 `certificate_unknown` alert로 끊음. 애플리케이션 도달 없음 | `scG1a03_certificateFromUntrustedCa_isRejected` |
| SC-G1A-04 | 통과 | 거부. 신뢰하는 CA가 서명한 만료 인증서를 보냈고 서버가 `certificate_unknown` alert로 끊음. 애플리케이션 도달 없음 | `scG1a04_expiredCertificate_isRejected` |
| SC-G1A-05 | 통과 | 거부. 신뢰하는 CA가 서명했고 유효기간 안이며 SC-G1A-01과 같은 DN이지만 CA의 CRL에 올라 있는 인증서를 보냈고, 서버가 `certificate_unknown` alert로 끊음. 애플리케이션 도달 없음 | `scG1a05_revokedCertificate_isRejectedOnNewConnection` |
| SC-G1A-06 | 통과 | 같은 TLS 연결의 첫 요청은 200. 고객사를 비활성화한 뒤 같은 연결의 다음 요청은 애플리케이션 필터가 403(`inactive`)으로 거부 | `scG1a06_customerDeactivatedWhileConnectionIsKept_isRejectedOnNextRequest` |
| SC-G1A-07 | 통과 | 첫 연결(전체 핸드셰이크)은 200. 애플리케이션의 등록 DN을 지운 뒤 같은 클라이언트 설정으로 새 TCP 연결을 열자 TLS 1.3 세션 재개로 핸드셰이크했고, 애플리케이션이 재개된 세션의 인증서를 받아 403(`unregistered`)으로 거부 | `scG1a07_resumedSessionAfterSubjectDnRemoval_isRejectedByApplication` |
| SC-G1A-08 | 해당 없음 (현재 M-1 SunJSSE 구성에 한함) | 서버(SunJSSE)가 발급한 세션 티켓에 early_data 확장이 없어 0-RTT가 허용되지 않음. 근거는 아래 | 테스트 없음. JSSE 핸드셰이크 로그 (4절) |

- 거부 단언은 협상 버전이 TLS 1.3이고, 응답·애플리케이션 도달이 없고, 서버가 보낸 alert(JSSE 메시지 `Received fatal alert: <이름>`)가 시나리오별 기대값과 같은지 확인한다. 클라이언트 쪽에서 난 TLS 실패는 이 단언을 통과하지 못한다.
- SC-G1A-03과 04는 같은 alert라서 alert만으로 원인이 구분되지 않는다. 테스트가 전제를 따로 확인한다. SC-G1A-03 인증서는 SC-G1A-01과 같은 DN이고 유효기간 안이며, 신뢰하지 않는 CA만 검증된다. SC-G1A-04 인증서는 신뢰하는 CA로 검증되고 만료됐다. SC-G1A-01이 대조군이다.
- 애플리케이션 도달 여부는 테스트 전용 서블릿 필터의 요청 수로 확인했다. 이 필터는 고객사 상태 확인보다 먼저 실행된다.
- 폐기의 구분: SC-G1A-05는 CA의 인증서 폐기(CRL, TLS 단계)다. SC-G1A-07은 애플리케이션에 등록된 주체 DN의 제거(애플리케이션 단계)이며 CRL은 바꾸지 않았다.
- SC-G1A-05의 원인 구분: TLS 1.3 서버는 거부 원인과 관계없이 `certificate_unknown`을 보내므로(SRC-50) alert로는 03·04와 구분되지 않는다. 테스트가 전제를 확인한다. 인증서가 신뢰하는 CA로 검증되고 유효기간 안이며, CA가 서명한 CRL에 이 인증서는 있고 SC-G1A-01의 인증서는 없다. 같은 서버 구성에서 SC-G1A-01이 대조군이다. 결함 주입으로 서버의 CRL만 빈 CRL로 바꾸면 같은 인증서가 200으로 수락되어 테스트가 실패했다. JSSE 핸드셰이크 로그에서 서버 쪽 원인은 `CertificateRevokedException: Certificate has been revoked`였다.
- SC-G1A-06의 같은 연결: 두 요청에서 서버가 본 클라이언트 포트가 같았다. TLS 1.3에는 재협상이 없다.
- SC-G1A-07의 세션 재개 확인
  - 테스트(CI 포함): 클라이언트가 서버의 인증서 요청을 받아 인증서를 고른 횟수가 전체 핸드셰이크에서 1회, 재개에서 0회. 결함 주입으로 두 번째 연결에 새 SSLContext를 쓰면 1회가 되어 테스트가 실패했다.
  - JSSE 핸드셰이크 로그(로컬 실행): 서버와 클라이언트 모두 `Resuming session`을 기록했고 ServerHello에 `pre_shared_key`가 있었다. 재개된 핸드셰이크에는 CertificateRequest, Certificate, CertificateVerify가 없었다(전체 핸드셰이크에는 있음).
  - 재개된 연결에서도 `clientCertificateSent=true`로 기록된다. 이 값은 세션의 로컬 인증서 유무이며, 재개에서 Certificate 메시지를 보냈다는 뜻이 아니다.
- SC-G1A-08 판정 근거
  - 실행: JSSE 핸드셰이크 로그에서 서버가 보낸 NewSessionTicket 2건의 확장 목록이 비어 있었다. 재개된 연결의 ClientHello와 EncryptedExtensions에도 early_data가 없었고, 로그 전체에 `early_data`가 나오지 않았다.
  - 소스: SunJSSE의 early_data 확장은 생성·소비 코드가 없고(SRC-48), TLS 1.3 서버의 NewSessionTicket은 빈 확장 목록으로 만든다(SRC-52).
  - 명세: early_data 확장이 없는 티켓의 PSK로는 early data가 허용되지 않는다(SPEC-66, 판단).
  - 한계: 0-RTT 요청을 직접 보내지 않았다. JSSE 클라이언트는 0-RTT를 보낼 수 없다. 규칙을 어기고 early data를 보내는 클라이언트에 대한 서버 동작은 확인하지 않았다. TLS 구현이나 구성이 바뀌면(G1-b의 프록시 등) 다시 판정한다.

### 2.2 M-2

| 시나리오 | 판정 상태 | 관찰 결과 | 테스트 |
| --- | --- | --- | --- |
| SC-G1A-01 | 통과 | TLS 1.3 핸드셰이크 후 HTTP 200. 공개키가 등록된 자체 서명 인증서의 주체 DN을 애플리케이션이 응답했고 테스트가 만든 인증서의 DN과 일치 | `scG1a01_registeredSelfSignedCertificate_isObtainedByApplication` |
| SC-G1A-02 | 통과 | 거부. 서버가 TLS 핸드셰이크 단계에서 `certificate_required` alert로 끊었고 애플리케이션에 도달하지 않음 | `scG1a02_noCertificate_isRejectedBeforeApplication` |
| SC-G1A-03 | 해당 없음 | PoC 계획 5.1절에서 "신뢰하지 않는 CA의 인증서 (M-1 구성)"으로 정의된 시나리오다. M-2는 CA를 신뢰 기준으로 쓰지 않는다. M-2에서 대응하는 경우(미등록 키, 같은 DN의 다른 키, 발급자와 주체가 다른 인증서)는 아래 회귀 확인에서 실행했고, 관문 시나리오로는 G2(SC-G2-02 ~ 04)에서 다룬다 | 테스트 없음 |
| SC-G1A-04 | 통과 | 거부. 공개키가 등록된 만료 자체 서명 인증서를 TLS는 수락했고(M-2는 TLS 단계에서 유효기간을 확인하지 않음) 애플리케이션 필터가 시계 기준으로 403(`outside-validity`) | `scG1a04_expiredSelfSignedCertificateWithRegisteredKey_isRejectedByApplication` |
| SC-G1A-05 | 통과 | 거부. 등록 공개키를 지우기 전에는 200, 지운 뒤 새 연결(새 SSLContext, 전체 핸드셰이크에서 인증서 선택 1회)은 403(`unregistered`). 폐기 방식은 PoC 계획의 "M-2: 등록 키 제거"이며, SC-G2-05의 반영 시간 측정은 하지 않았다 | `scG1a05_removedKey_isRejectedOnNewConnection` |
| SC-G1A-06 | 통과 | 같은 TLS 연결의 첫 요청은 200. 고객사를 비활성화한 뒤 같은 연결의 다음 요청은 403(`inactive`). 두 요청에서 서버가 본 클라이언트 포트가 같았다 | `scG1a06_customerDeactivatedWhileConnectionIsKept_isRejectedOnNextRequest` |
| SC-G1A-07 | 통과 | 첫 연결(전체 핸드셰이크)은 200. 등록 공개키를 지운 뒤 같은 클라이언트 설정으로 새 TCP 연결을 열자 TLS 1.3 세션 재개로 핸드셰이크했고 애플리케이션이 403(`unregistered`)으로 거부 | `scG1a07_resumedSessionAfterKeyRemoval_isRejectedByApplication` |
| SC-G1A-08 | 해당 없음 (현재 M-2 SunJSSE 구성에 한함) | 서버가 발급한 세션 티켓 2건의 확장 목록이 비어 있었고 JSSE 로그 전체에 `early_data`가 없었다. 근거와 한계는 M-1과 같다(2.1절). 신뢰 관리자가 바뀐 구성이라 다시 관찰했다 | 테스트 없음. JSSE 핸드셰이크 로그 (4절) |

- 거부 단계: TLS 단계 거부는 2.1절과 같은 단언(협상 버전 TLS 1.3, 응답 없음, 서버가 보낸 alert, 애플리케이션 도달 없음)으로 확인했다. 애플리케이션 단계 거부는 요청이 애플리케이션에 한 번 도달했고 등록 키 대조 필터가 403과 사유를 응답한 것으로 확인했다.
- SC-G1A-07의 세션 재개 확인: 인증서 선택 횟수가 전체 핸드셰이크 1회, 재개 0회였다(테스트, CI 포함). JSSE 핸드셰이크 로그(로컬 실행)에서 서버와 클라이언트 모두 `Resuming session`을 기록했고, 재개된 핸드셰이크에는 CertificateRequest, Certificate, CertificateVerify가 없었다.

**기본 검증기 교체의 회귀 확인 (M-2, 실제 TLS 연결)**

| 확인 | 관찰 결과 | 테스트 |
| --- | --- | --- |
| 같은 주체 DN, 미등록 공개키 | TLS는 수락, 애플리케이션이 403(`unregistered`) | `sameSubjectDnWithUnregisteredKey_isRejectedByApplication` |
| CA가 발급한 인증서(공개키는 등록) | TLS는 CA 체인을 검증하지 않고 수락, 애플리케이션이 403(`not-self-issued`) | `caIssuedCertificateWithRegisteredKey_isRejectedAsNotSelfIssued` |
| 등록된 인증서와 맞지 않는 개인키 | 서버가 `handshake_failure` alert로 끊었고 애플리케이션에 도달하지 않음. JSSE 로그의 서버 쪽 원인은 `Invalid CertificateVerify signature` | `privateKeyNotMatchingRegisteredCertificate_isRejectedByTls` |
| 컨트롤러가 없는 경로, `/error` | 미등록 공개키로 요청하면 두 경로 모두 403(`unregistered`). `/error` 요청은 REQUEST 디스패치다 | `unmappedAndErrorPaths_requireRegisteredKey` |
| 실제 ERROR 디스패치 | `/WEB-INF/web.xml`은 Tomcat이 필터 체인 전에 404로 끝내고 `/error`로 ERROR 디스패치한다. 미등록 공개키는 403(`unregistered`), 등록 공개키는 같은 디스패치가 필터를 통과해 404(Spring 오류 응답). REQUEST 디스패치만 세는 요청 카운터는 0이었다 | `tomcatErrorDispatch_requiresRegisteredKey` |
| 인증서 서명 알고리즘 제약 | 등록된 P-256 키의 자체 서명 인증서를 SHA224withECDSA로 서명하면 서버가 `certificate_unknown`으로 끊었고 애플리케이션에 도달하지 않음. 대조군 SC-G1A-01(SHA256withECDSA)은 200. 서버 쪽 원인(로컬 JSSE 핸드셰이크 로그)은 `Certificates do not conform to algorithm constraints` | `certificateSignedWithAlgorithmOutsideSupportedSignatureSchemes_isRejectedByTls` |
| 클라이언트의 서버 인증서 검증 | 서버 인증서를 서명하지 않은 CA만 신뢰하는 클라이언트는 PKIX 실패로 핸드셰이크를 끝내지 못했고 애플리케이션에 도달하지 않음 | `clientStillRejectsServerCertificateItDoesNotTrust` |

- 서명 알고리즘별 관찰(저장소 밖 관찰 실험, 등록된 P-256 키): SHA256·SHA384·SHA512withECDSA는 200, SHA224withECDSA와 SHA3-256withECDSA는 TLS 단계 거부, SHA1withECDSA는 200(수락). 실행으로 확인한 범위는 SunJSSE의 신뢰 관리자 래퍼가 인증서 서명 알고리즘을 서버가 TLS 1.3에서 지원하는 서명 방식 목록과 대조하는 부분이다(SRC-55). 신뢰 관리자를 `X509ExtendedTrustManager`로 바꾸면(래퍼 없음) 같은 인증서가 수락됐다(4절 결함 주입).
- SHA1withECDSA 인증서 수락은 관찰 사실이다. JDK 기본 설정에서 ecdsa_sha1은 핸드셰이크 서명에만 비활성이고 인증서 서명 방식으로는 허용된다(`java.security`의 `jdk.tls.disabledAlgorithms`). 인증서 서명 알고리즘을 제한하는 정책은 두지 않았다.
- 개인키 불일치는 기존 테스트 클라이언트(`TlsTestClient`)에 인증서 체인과 다른 개인키를 돌려주는 키 관리자를 테스트 안에서 넘겨 실행했다. 별도 하네스는 쓰지 않았다. CertificateVerify를 보내지 않고 Finished를 보내는 경우는 JSSE 클라이언트로 만들 수 없어 실행하지 않았다(소스 확인, SRC-54).
- 단위 테스트: 신뢰 관리자(`SelfSignedClientTrustManagerTest` 6건), 커스터마이저(`SelfSignedClientConfigurationTest` 2건), 필터와 레지스트리(`RegisteredKeyFilterTest` 14건: 인증서 없음·빈 체인, 발급자와 주체 다름, 유효기간 전후와 경계, 미등록·제거된 키, 비활성, 오류 디스패치, P-256 외 키 등록 거부, 다른 고객사 키 등록 거부).
- 결함 주입: 4절.

### 2.3 SC-G1A-09·10 (M-1, M-2, 보호 API)

| 시나리오 | 계열 | 판정 상태 | 관찰 결과 | 테스트 |
| --- | --- | --- | --- | --- |
| SC-G1A-09 | M-1 | 보호 API 부분 통과. 토큰 엔드포인트 부분 미실행 | 같은 TLS 연결의 첫 요청(대조)은 200. 두 번째 요청을 담은 클라이언트 → 서버 application_data 레코드에 변조(암호문 1바이트 변경)와 삽입(직전 application_data 레코드를 한 번 더 넣음)을 각각 한 번 적용했다. 두 경우 모두 서버가 `bad_record_mac` alert로 연결을 끊었고, 변조된 요청은 애플리케이션의 첫 필터(인증 앞)와 보호 API에 도달하지 않았다. 보호 API가 받은 요청은 대조 요청 1건뿐이었다. 서버 쪽 원인(로컬 JSSE 로그)은 `Fatal (BAD_RECORD_MAC): Tag mismatch` | `G1aM1RequestTamperingTest` `SC-G1A-09 MODIFY`, `SC-G1A-09 INSERT` |
| SC-G1A-09 | M-2 | 보호 API 부분 통과. 토큰 엔드포인트 부분 미실행 | M-1과 같다 | `G1aM2RequestTamperingTest` 같은 이름 |
| SC-G1A-10 | M-1 | 보호 API 부분 검증 불충분. 토큰 엔드포인트 부분 미실행 | 재암호화(프록시 자기 인증서: 고객사 CA 발급, 미등록 DN)와 평문 전달 두 구성에서 대조(변조 없음), 본문, 쿼리, `Idempotency-Key` 변조를 실행했다. 프록시는 네 경우 모두 요청을 애플리케이션에 전달했다. 서버가 실제로 받은 값(인증 필터 앞에서 기록)은 대조 경우 원래 값, 변조 경우 변조된 값(`transfer-999`, `channel=xyz`, `key-9999`)이었다. 인증 결과: 모든 요청이 애플리케이션에 도달해 인증 단계에서 403으로 거부됐다(재암호화 `unregistered`, 평문 `no-certificate`). 대조 요청도 같은 사유로 거부됐다. 서버의 실제 수신값: 보호 API는 어떤 요청도 받지 않았다 | `G1aM1RequestTamperingTest` `SC-G1A-10 re-encrypt *`, `SC-G1A-10 plaintext *` |
| SC-G1A-10 | M-2 | 보호 API 부분 검증 불충분. 토큰 엔드포인트 부분 미실행 | M-1과 같다. 재암호화 구성의 프록시 인증서는 공개키가 등록되지 않은 자체 서명 인증서이고 거부 사유는 `unregistered`, 평문 구성은 `no-certificate` | `G1aM2RequestTamperingTest` 같은 이름 |

- SC-G1A-09 수신값: 서버가 받은 요청은 대조 요청 1건뿐이고 그 값은 보낸 값과 같았다.
- SC-G1A-09 대상 레코드 확인: 중계는 대조 요청의 응답을 받은 뒤 무장해 다음 클라이언트 → 서버 application_data 레코드 하나에만 적용하고, 적용한 레코드의 순번·유형·길이와 직전 application_data 레코드의 길이를 기록한다. 테스트는 적용이 정확히 한 번, 유형 23(application_data)인지 확인한다. 두 요청의 HTTP 바이트 수가 다르게 만들고(190, 209), 대상 레코드 길이와 직전 레코드 길이에서 각 요청 길이를 뺀 값이 같은지 확인해 대상이 두 번째 요청의 레코드, 직전이 첫 요청의 레코드임을 확인했다. 관찰한 레코드 길이는 242, 223(두 값 모두 요청 길이 + 33)이었다. 결함 주입으로 중계가 바이트를 바꾸지 않게 하면 4건 모두 실패했다(4절).
- SC-G1A-09의 기대 alert는 TLS 1.3에서 관찰한 JSSE 동작이다. 명세상 근거는 이번에 확인하지 않았다.
- SC-G1A-10 판정 근거: 같은 구성에서 변조하지 않은 대조 요청이 수락되고 변조 요청만 거부돼야 변조 탐지로 본다. 대조 요청까지 인증 단계에서 거부됐으므로 이 거부는 인증 실패이며 변조 탐지가 아니다. 무결성 결과를 관찰할 수 없어 검증 불충분으로 기록한다(저장소 소유자가 실행 전에 정한 기준). 이 구성의 M-1·M-2는 L7 종료 프록시 뒤에서 고객사를 인증할 수 없다. 고객사 인증서는 프록시에서 끝나고, 프록시는 고객사 개인키를 갖지 않으며(A3 전제), 프록시가 전달한 고객사 신원을 받는 경로가 애플리케이션에 없다.
- SC-G1A-10 수신값 확인: 응답은 프록시를 거치므로 수신값의 근거로 쓰지 않는다. 서버가 실제로 받은 쿼리, `Idempotency-Key`, 본문은 인증 필터보다 먼저 실행되는 테스트 필터가 기록하고, 업무 처리 도달은 보호 API 메서드의 호출 인자로 본다. 테스트는 프록시의 변조 기록과 별개로 서버 수신값이 기대한 값(대조는 원래 값, 변조는 변조된 값)인지 확인한다. 결함 주입으로 프록시가 변조 기록만 남기고 값을 바꾸지 않게 하면 변조 경우 12건이 실패했다. 결함 주입으로 인증 필터가 보호 API를 건너뛰게 하면 16건 모두 실패했고, 그 주입 상태에서 보호 API는 변조된 값(`key-9999`, `transfer-999` 등)을 받고 200을 응답했다. 이것은 인증을 제거한 주입 상태의 관찰이며 판정 근거가 아니다.
- 프록시는 고객사 인증서를 요청하지 않아 클라이언트는 인증서를 보내지 않았다(`clientCertificateSent=false`). 이 구성의 한계는 6절에 적었다.

## 3. 구성

### 3.1 M-1

| 항목 | 내용 |
| --- | --- |
| 리스너 | Spring Boot 내장 Tomcat이 TLS를 직접 종료한다 (D-X74). `server.ssl.client-auth=need` → Tomcat `certificateVerification=required` (SRC-43, SRC-44) |
| 신뢰 저장소 | 고객사 CA 인증서 하나만 둔다. JDK 기본 CA 목록은 쓰지 않는다 |
| 인증서 | 테스트 실행 중 JDK keytool로 임시 폴더에 생성하고 실행이 끝나면 삭제한다. EC P-256, SHA256withECDSA (D-X75). 고객사 인증서는 `eku=clientAuth`, 서버 인증서는 `localhost`·`127.0.0.1` SAN |
| 테스트 클라이언트 | 같은 JVM에서 SSLSocket으로 실제 TCP·TLS 연결을 만들고 HTTP/1.1 요청을 보낸다. 서버 인증서와 호스트 이름을 검증한다. 서버가 알린 CA 목록과 관계없이 지정한 인증서를 보낸다 |
| TLS 버전 | 고정하지 않았다. 협상 결과는 모든 시나리오에서 TLS 1.3 |
| 폐기 확인 | 고객사 CA가 서명한 CRL 파일을 Tomcat의 SSLHostConfig에 지정해 PKIX 폐기 확인을 켠다(SRC-46, SRC-49). CRL은 테스트 실행 중 keytool `-gencrl`로 만든다(`-id`는 10진수 일련번호, Temurin 25.0.5.1에서 실행 확인). 실패 경로는 `CrlConfigurationTest`로 확인했다. 설정이 없거나 비어 있으면 Spring 컨텍스트 시작이 실패하고, TLS 설정(SSLHostConfig)이 없는 커넥터에는 커스터마이저가 예외를 던진다. 실제 HTTPS 서버의 기동 실패로는 확인하지 않았다 |
| 고객사 상태 (PoC 실험 구성) | 메모리에 고객사별 등록 주체 DN과 활성 여부를 둔다. 요청마다 서블릿 필터가 인증서의 주체 DN(RFC 2253 문자열, 완전 일치, SRC-09)으로 고객사를 찾고, 미등록이나 비활성이면 403과 사유를 응답한다. 애플리케이션 수준 상태 확인의 범위(T-27)는 미정이며 403은 관찰용 응답이다. 관리 API는 없고 테스트가 상태를 바꾼다 |
| 확장 방식 | E1 (Spring Boot 설정 속성과 SSL 번들), E2 (TomcatConnectorCustomizer로 CRL 지정). 교체한 기본 검증기 없음. 기본 CA·유효기간 검증은 같은 구성의 SC-G1A-01 ~ 04로 확인 |

주체 DN 대조는 보호 경로의 고객사 상태 확인에만 넣었다. 토큰 엔드포인트의 tls_client_auth는 다루지 않았다.

### 3.2 M-2

| 항목 | 내용 |
| --- | --- |
| 리스너 | Spring Boot 내장 Tomcat이 TLS를 직접 종료한다 (D-X74). 신뢰 저장소는 두지 않는다 |
| 클라이언트 인증서 요구 | TomcatConnectorCustomizer(E2)가 모든 SSLHostConfig에 `certificateVerification=required`와 `trustManagerClassName`(M-2 전용 신뢰 관리자)을 지정한다. Tomcat은 신뢰 관리자 클래스 이름이 있으면 신뢰 저장소 대신 그 클래스의 인스턴스 하나를 쓴다 (SRC-53) |
| 신뢰 관리자 (M-2 전용) | 비어 있지 않은 클라이언트 체인을 CA 검증 없이 받아들이고, 서버 인증서 검증에 쓰이면 항상 거부하며, CertificateRequest에 CA 목록을 넣지 않는다. 범용 Trust-All이 아니다. `X509ExtendedTrustManager`가 아닌 `X509TrustManager`로 구현해 JSSE가 래퍼로 감싸 알고리즘 제약을 확인하게 했다 (SRC-55) |
| 인증 필터 | 요청마다 인증서 있음 → 발급자 = 주체(self-issued) → 주입한 시계 기준 유효기간(경계 포함, SPEC-67) → 등록 공개키와 바이트 일치 → 고객사 활성 순으로 확인하고, 하나라도 맞지 않으면 403과 사유를 응답한다. 모든 경로에 적용하고 다른 애플리케이션 필터보다 먼저 실행한다. `OncePerRequestFilter`인 `@Component` 필터라 Spring Boot가 모든 디스패치 유형으로 등록하고(SRC-57), 필터는 ERROR·ASYNC 디스패치를 건너뛰지 않는다(SRC-58). 실제 ERROR 디스패치는 실행으로 확인했고 ASYNC 디스패치는 해당 경로가 없어 실행하지 않았다. 403은 관찰용 응답이다 |
| 고객사 상태 (PoC 실험 구성) | 메모리에 고객사별 등록 공개키(X.509 SubjectPublicKeyInfo 인코딩)와 활성 여부를 둔다. 비교 기준은 SRC-10과 같은 공개키 바이트 비교다. EC P-256 키만 등록한다(D-X75). 공개키 등록 방식(U-30)과 애플리케이션 수준 상태 확인의 범위(T-27)는 미정이다 |
| 인증서 | 테스트 실행 중 keytool로 만든 자체 서명 인증서. EC P-256, SHA256withECDSA (D-X75), `ku=digitalSignature`, `eku=clientAuth`. M-2는 이 두 확장을 확인하지 않는다 |
| 확장 방식 | E1 (SSL 번들: 서버 키 저장소), E2 (TomcatConnectorCustomizer, JDK 공개 인터페이스 `X509TrustManager` 구현). 클라이언트 인증서용 기본 신뢰 관리자를 교체했다 |

**기본 검증기 교체로 사라지는 검증과 유지되는 검증**

| 검증 | 기본 구성 (JSSE PKIX, M-1) | M-2 | 근거 |
| --- | --- | --- | --- |
| 인증서 없음 거부 | TLS 단계 | 유지 (TLS 단계, `required`) | 실행 (SC-G1A-02) |
| 개인키 소유 증명 (CertificateVerify 서명) | TLS 단계 | 유지. 서버는 받은 인증서의 공개키로 CertificateVerify를 검증하고, 기대한 CertificateVerify 없이 Finished가 오면 거부한다. 신뢰 관리자와 무관하다 | 소스 확인 (SRC-54). 서명 불일치는 실행, CertificateVerify 생략은 미실행 |
| CertificateVerify 서명 방식 제한 | TLS 단계 | 유지 (서버가 지원하는 서명 방식만 수락) | 소스 확인 (SRC-54) |
| 인증서 체인의 알고리즘 제약 | TLS 단계 (PKIX 검증) | 유지 (JSSE의 신뢰 관리자 래퍼) | 서버 지원 서명 방식 목록과의 대조는 실행 (SHA224withECDSA 거부, 결함 주입). 키 길이 등 JDK 비활성 알고리즘 설정의 나머지 조건은 소스 확인만 (SRC-55). 레지스트리가 P-256 키만 받아 키 길이 조건은 실행할 수 없다 |
| CA 체인과 신뢰 앵커 | TLS 단계 | 사라짐. 등록 공개키 대조가 대신한다 | 실행 (CA 발급 인증서, 미등록 키) |
| 유효기간 | TLS 단계 | TLS 단계에서는 사라짐. 애플리케이션 필터가 시계로 확인 | 실행 (SC-G1A-04), 단위 테스트 (경계) |
| 폐기 | TLS 단계 (M-1은 CRL 지정) | 사라짐. 등록 공개키 제거가 대신한다 | 실행 (SC-G1A-05·07) |
| KeyUsage `digitalSignature`, EKU `clientAuth` | TLS 단계 (체인에 신뢰 앵커가 아닌 종단 인증서가 있을 때) | 사라짐. 확인하지 않는다 | 소스 확인 (SRC-56) |
| 발급자 = 주체 (self-issued) | 해당 없음 | 애플리케이션 필터 | 실행 |
| 인증서 자체의 서명 (self-signed) | 해당 없음 | 확인하지 않는다 | 아래 |

**self-issued와 self-signed.** RFC 5280 3.2절은 두 용어를 CA 인증서에 대해 정의한다. self-issued는 발급자와 주체가 같은 인증서이고, self-signed는 그중 인증서에 담긴 공개키로 서명을 검증할 수 있는 인증서다(SPEC-67). RFC 8705 2.2절은 이 방식에서 서버가 클라이언트 인증서 체인을 검증하지 않고, 핸드셰이크에서 제시된 인증서가 그 고객사에 등록된 인증서와 일치하면 인증한다고 정한다. 인증서가 self-signed여야 한다는 요구는 2.2절에 없다(SPEC-63 중 2.2절 확인). 기존 문서가 요구하는 확인은 발급자 = 주체와 공개키 대조(T-36, SRC-10)와 발급자와 주체가 다른 인증서의 거부(SC-G2-04)다. M-2 PoC는 이 범위만 확인하고 인증서 자체의 서명은 확인하지 않는다. 개인키 소유는 CertificateVerify가 증명한다(판단).

### 3.3 `optionalNoCA` 실행 확인 (미채택)

M-2 구성 후보로 Tomcat의 `certificateVerification=optionalNoCA`를 실제 HTTPS로 확인했다(2026-12-16, 저장소 밖 실험 프로젝트, 같은 버전 조합). E1(SSL 번들)과 E2(TomcatConnectorCustomizer로 `optionalNoCA` 지정)를 쓰고 신뢰 관리자는 바꾸지 않았다. 클라이언트는 서버 인증서와 호스트 이름을 검증하고 지정한 자체 서명 인증서를 항상 보냈다. 기동 후 서버 설정 값이 `OPTIONAL_NO_CA`임을 읽어 확인했다.

| 경우 | 서버 신뢰 저장소 | 클라이언트 인증서 | 결과 |
| --- | --- | --- | --- |
| W1 | 있음 (다른 자체 서명 인증서 1건) | 자체 서명, 신뢰 저장소에 없음 | 인증서 전송. 서버가 `certificate_unknown`으로 거부, 애플리케이션 도달 없음 |
| W2 (대조) | 있음 | 자체 서명, 신뢰 저장소에 있음 | 200, 애플리케이션이 인증서 취득 |
| W3 | 있음 | 없음 | 핸드셰이크 성공, 애플리케이션 도달, 인증서 없음 |
| N1 | 없음 | 자체 서명 | 인증서 전송. 서버가 `certificate_unknown`으로 거부, 애플리케이션 도달 없음 |
| N2 | 없음 | 없음 | 핸드셰이크 성공, 애플리케이션 도달, 인증서 없음 |

- W1·N1의 서버 쪽 원인(JSSE 핸드셰이크 로그): JSSE 기본 신뢰 관리자의 `PKIX path building failed`. N에서 서버가 JDK 기본 신뢰 저장소로 검증했다는 것은 추정이다(로그의 기본 신뢰 저장소 로드가 서버 쪽 것인지 로그만으로 구분되지 않음).
- 판단: 이 구성(Tomcat 11.0.27 NIO + JSSE, Spring Boot 4.2.0, JDK 25.0.5.1)에서 `optionalNoCA`는 클라이언트 인증서를 선택 사항으로 만들 뿐 CA 검증을 생략하지 않았다(SRC-44·46과 일치). 그래서 M-2 구성으로 채택하지 않았다. Tomcat의 OpenSSL 구현, TLS 1.2, 다른 버전은 실행하지 않았으며, 이 결과를 M-2나 `self_signed_tls_client_auth`가 불가능하다는 뜻으로 일반화하지 않는다.
- 실험 코드와 로그는 저장소에 넣지 않았다.

### 3.4 SC-G1A-09·10 구성

| 항목 | 내용 |
| --- | --- |
| 보호 API (PoC 임시) | M-1, M-2 각각 `POST /operations`. 쿼리, `Idempotency-Key` 헤더(필수), JSON 본문(`operationId`, `content`)을 받아 200을 응답한다. 앞단 인증 필터(M-1 고객사 상태 확인, M-2 등록 키 대조)를 거친다. 자원 이름, 본문 형식, 응답은 실험용이며 정식 API 계약이 아니다. PoC 계획 1.2절의 operationId 고객사별 유일성은 확인하지 않는다(후속 관문). 기존 `GET /client-certificate`는 그대로 둔다 |
| TLS 레코드 변조 중계 (SC-G1A-09) | `scenarios` 모듈의 TCP 중계(`TlsRecordTamperingRelay`). TLS 레코드 헤더만 해석하고 복호화하지 않는다. 무장하면 클라이언트 → 서버 방향의 다음 application_data 레코드 하나에 변조(암호문 가운데 1바이트 XOR 0x01) 또는 삽입(직전 application_data 레코드의 사본을 대상 앞에 넣음)을 적용한다. 서버 → 클라이언트 방향은 그대로 전달한다 |
| TLS 종료 변조 프록시 (SC-G1A-10) | `scenarios` 모듈의 `TlsTerminatingTamperingProxy`. 침해된 L7 종료 프록시(A3-b)를 재현한다. 서버 키 저장소(Sandbox 서버 인증서)로 TLS를 종료하고, 고객사 인증서를 요청하지 않으며, 고객사 신원을 전달하지 않는다. Content-Length 요청 하나를 읽어 요청 줄(쿼리), 헤더 값, 본문 중 하나를 같은 길이의 값으로 치환하고 Content-Length를 다시 계산해 전달한다. 다음 구간은 재암호화(프록시 자기 인증서로 TLS) 또는 평문이다. 연결과 읽기에 10초 제한 시간을 두고, `close()`는 쓰고 있는 클라이언트·애플리케이션 쪽 소켓을 모두 닫은 뒤 작업 스레드가 끝나기를 기다린다(끝나지 않으면 예외). 요청을 보내지 않고 멈춘 연결을 둔 채 닫아도 소켓과 작업 스레드가 남지 않음을 테스트 도구 확인 테스트(`tamperingProxyClose_releasesBlockedConnectionAndWorker`, M-1 클래스)로 확인했다 |
| 프록시 자기 인증서 | M-1: 고객사 CA가 발급했고 주체 DN이 고객사로 등록되지 않은 인증서(TLS 단계를 통과해 애플리케이션 인증 단계에서 판단되게 함). M-2: 공개키가 등록되지 않은 자체 서명 인증서 |
| 테스트 전용 HTTP 커넥터 | SC-G1A-10 평문 전달을 위해 이 테스트 클래스에서만 Tomcat 커넥터를 더한다(`WebServerFactoryCustomizer`). 테스트 프록시만 접속하므로 루프백 주소(`address` 127.0.0.1)에만 바인딩하도록 설정한다. 설정값은 테스트가 단언한다(`plaintextConnector_isConfiguredWithLoopbackAddress`, M-1·M-2). 실제 바인딩은 테스트 실행 중 OS의 LISTEN 소켓 목록(`netstat`)으로 로컬에서 관찰했고 자동 테스트로 확인하지 않는다. 관찰 결과 평문 커넥터는 `127.0.0.1`, 기존 HTTPS 커넥터는 `0.0.0.0`이었다. 기본 애플리케이션 설정과 인증 정책은 바꾸지 않았다. 이 커넥터로 받은 요청에도 같은 서블릿 필터가 적용된다 |
| 관찰 지점 | 애플리케이션 도달: 인증 필터보다 먼저 실행되는 테스트 필터의 요청 수(2.1절과 같은 구성). 서버의 실제 수신값: 같은 위치의 테스트 필터가 기록한 쿼리, `Idempotency-Key`, 본문(본문은 읽은 뒤 뒤쪽이 다시 읽을 수 있게 넘김). 업무 처리 도달: 보호 API 메서드의 호출 인자(`@MockitoSpyBean`). 기록 필터는 이 두 테스트 클래스의 컨텍스트에만 있고 운영 코드와 SC-G1A-01 ~ 08 테스트에는 없다. 인증 필터는 요청 본문을 읽지 않는다(소스 확인). 기록 필터를 더하기 전(98701ad)과 후의 실행에서 SC-G1A-10 인증 결과(403과 사유)와 SC-G1A-09 대조 요청의 보호 API 수신 인자·응답(200)이 같았다. 다시 읽을 수 있게 넘기는 것은 `getInputStream()`이며 `getReader()`는 넘기지 않는다(보호 API의 JSON 본문은 `getInputStream()`으로 읽힌다) |
| HAProxy와의 구분 | D-X74는 L7 TLS 종료 구성이 필요한 시나리오에 HAProxy를 쓰고, 요청이나 TLS 레코드의 변조는 PoC 계획 1.2절의 변조 프록시가 맡는다고 정한다. SC-G1A-10은 프록시 프로세스가 침해된 경우(A3-b)를 재현하므로 변조 프록시가 L7 종료 프록시 역할을 직접 했고, HAProxy는 쓰지 않았다. D-X74는 바꾸지 않았다. 미검증: HAProxy의 L7 종료 구성, 프록시가 고객사 인증서를 헤더 등으로 전달하고 애플리케이션이 이를 받는 구성(현재 M-1·M-2에 그 경로가 없다). 후속 검증 시점(제안): HAProxy는 처음 쓰는 G1-b에서 버전을 고정하고, L7 종료와 고객사 신원 전달 구성은 정식 배포 구조 비교(U-06)에서 L7 종료가 후보로 남을 때 검증한다 |
| 코드 위치 | 중계 코드는 기존 `scenarios` 모듈에 두었다. PoC 계획 1.3절의 `harness/`는 계획 경로이며 새 Gradle 모듈과 의존성은 추가하지 않았다 |

## 4. 재현 정보

| 항목 | 내용 |
| --- | --- |
| 커밋 | 실행 증거별 기준 커밋. a792ae1: `./gradlew clean test` 16건(`CrlConfigurationTest` 없음), JSSE 핸드셰이크 로그, 결함 주입. 9682986: `./gradlew clean test` 20건. 5ae4e6f: `./gradlew clean test` 20건. M-2 증거는 모두 커밋 직전 작업 트리에서 실행했고, 실행 뒤에는 코드를 바꾸지 않고 문서만 고쳐 커밋했다. 7cc9725: `./gradlew clean test` 53건, JSSE 핸드셰이크 로그(SC-G1A-07, 개인키 불일치), 결함 주입 8건. 9ad8fe6: `./gradlew clean test` 55건, JSSE 핸드셰이크 로그(알고리즘 제약), 결함 주입 2건. 9ad8fe6 다음의 리뷰 대응 커밋(`RegisteredKeyFilterTest`의 오류 디스패치 단위 테스트 수정, 이 행을 고친 커밋): `./gradlew clean test` 55건, 오류 디스패치 결함 주입 1건. 근거와 한계: 9ad8fe6과 그 다음 커밋은 실행 뒤 작업 트리의 `poc/`가 커밋과 같았고 실행 시각 이후 수정된 소스가 없었다(파일 수정 시각으로 확인). 7cc9725는 실행 뒤 커밋 전까지 바뀐 소스가 결함 주입 원본 복원(SHA-256 일치)뿐이라는 작업 기록과 수정 시각, 결과 XML의 테스트 이름이 커밋의 테스트와 같다는 점에 근거한다. `G1aM2ScenarioTest`는 뒤에 다시 수정돼 7cc9725 시점의 수정 시각이 남아 있지 않다. SC-G1A-09·10: 98701ad(커밋 직전 작업 트리)로 `./gradlew clean test` 75건, JSSE 핸드셰이크 로그(SC-G1A-09), 결함 주입 3건을 실행했다. f1c4d9b(서버 수신값 기록, 프록시 자원 해제, 평문 커넥터 루프백 바인딩)의 코드로 `./gradlew clean test` 76건, 결함 주입 6건, 바인딩 관찰을 다시 실행했다. f1c4d9b 다음의 리뷰 대응 커밋(평문 커넥터 주소 설정 단언, 이 문장을 고친 커밋)의 코드로 `./gradlew clean test` 78건과 루프백 지정 제거 결함 주입 1건을 실행했다. SC-G1A-09 JSSE 로그는 98701ad 실행분이며, 이후 바뀐 것은 테스트 단언과 프록시뿐이고 중계는 바뀌지 않았다 |
| 명령 | `poc/`에서 `./gradlew clean test` |
| 환경 | Windows 11 x64, Eclipse Temurin 25.0.5.1+2, Gradle 9.9.4 (Wrapper, 배포본 SHA-256 고정), Spring Boot 4.2.0, Apache Tomcat 11.0.27 (실행 로그 기준) |
| 결과 | 종료 코드 0. M-1: `G1aM1ScenarioTest` 7건, `CustomerStatusFilterTest` 7건, `CrlConfigurationTest` 4건, `ClientCertificateControllerTest` 2건. M-2: `G1aM2ScenarioTest` 11건, `RegisteredKeyFilterTest` 14건, `SelfSignedClientConfigurationTest` 2건, `SelfSignedClientTrustManagerTest` 6건. 모두 53건 통과, 실패·건너뜀 0 (커밋 7cc9725). 리뷰 대응 후 `G1aM2ScenarioTest`가 13건이 되어 모두 55건 통과, 실패·건너뜀 0 (커밋 9ad8fe6과 그 다음 리뷰 대응 커밋에서 각각 실행). M-1 코드는 바뀌지 않았고 같은 실행에서 회귀로 다시 통과했다. SC-G1A-09·10을 더한 뒤 `G1aM1RequestTamperingTest` 12건(시나리오 10건, 프록시 자원 해제 확인 1건, 평문 커넥터 주소 설정 확인 1건), `G1aM2RequestTamperingTest` 11건(시나리오 10건, 평문 커넥터 주소 설정 확인 1건)이 늘어 모두 78건 통과, 실패·건너뜀 0. 98701ad에서는 75건, f1c4d9b에서는 76건이었다. 기존 55건(SC-G1A-01 ~ 08과 회귀 확인)은 같은 실행에서 다시 통과했다. 테스트 클래스는 매개변수 테스트이며 결과 이름은 `SC-G1A-09 MODIFY`처럼 시나리오와 경우를 나타낸다. 공유 코드: M-2 추가 때 `TestPki`의 자체 서명 인증서에 유효기간·서명 알고리즘 인자를, `TlsTestClient`에 연결을 닫는 마지막 요청의 Content-Length 없는 응답 읽기를 추가했다. SC-G1A-09·10에서는 `TlsTestClient`에 `Request` 레코드와 한 연결 다중 요청용 `send`(POST 본문 포함), 결과의 `requestBytes`를 추가하고 기존 `get`·`getTwice`가 `send`를 거치게 했다. `TestPki`에는 서버용 `serverSslContext`를 추가했다. 기존 GET 요청의 바이트가 같다는 것은 소스 확인이다(요청 줄과 Host·Connection 헤더의 순서가 같음). 바이트를 실행으로 비교하지는 않았고, 같은 실행에서 SC-G1A-01 ~ 08이 회귀로 통과했다 |
| 증거 | Gradle 테스트 결과 XML의 표준 출력 `[evidence]` 줄 (시나리오, 핸드셰이크 완료 여부, 인증서 전송 여부, TLS 버전, 상태 코드, 거부 사유, 실패 원인). 판정 근거는 이 로컬 실행 산출물이며, CI의 `poc-tests` 결과는 넣지 않았다 |
| JSSE 핸드셰이크 로그 | 같은 명령에 환경 변수 `JAVA_TOOL_OPTIONS=-Djavax.net.debug=ssl:handshake`를 주고 M-1은 SC-G1A-05·07, M-2는 SC-G1A-07과 개인키 불일치(7cc9725), 알고리즘 제약 테스트(9ad8fe6), SC-G1A-09(M-1, M-2)만 실행했다. 테스트 세션의 핸드셰이크 값이 들어 있어 저장소에 넣지 않았다 |
| 결함 주입 (M-2) | 한 번에 하나씩 바꾸고 `./gradlew :m2:test`를 실행한 뒤 되돌렸다(되돌린 파일의 SHA-256이 원본과 같음을 확인). 8건 모두 테스트가 실패했다. 키 대조 제거: 미등록 키·CA 발급·경로 시나리오와 단위 테스트 등 5건(SC-G1A-04·CA 발급은 다른 고객사 키 등록 거부로 실패). 키 제거 무효화: SC-G1A-05·07과 단위 테스트 3건. 유효기간 확인 제거: SC-G1A-04와 단위 테스트 3건. 발급자 = 주체 확인 제거: 2건. 비활성 확인 제거: SC-G1A-06 등 2건. 오류 디스패치 건너뛰기: 단위 테스트 1건(`asyncAndErrorDispatches_areNotSkipped`. `errorDispatch_isFiltered`는 오류 요청 URI 속성이 없어 통과했다, 5절). 신뢰 관리자 지정 제거: SC-G1A-01 등 10건(서버가 JDK 기본 신뢰 저장소로 검증). `required` 대신 `optional`: SC-G1A-02 등 2건. 리뷰 대응 후 2건을 더했다(9ad8fe6). 신뢰 관리자를 `X509ExtendedTrustManager`로 변경: 알고리즘 제약 테스트와 클래스 계층 단위 테스트 2건 실패. 오류 디스패치 건너뛰기(`shouldNotFilterErrorDispatch` true): 실제 ERROR 디스패치 테스트와 `asyncAndErrorDispatches_areNotSkipped` 2건 실패. 이 테스트를 고친 뒤(5절) 같은 주입을 다시 실행해 `errorDispatch_isFiltered`까지 3건 실패했다 |
| 결함 주입 (SC-G1A-09·10) | 한 번에 하나씩 바꾸고 두 테스트 클래스(21건)를 실행한 뒤 되돌렸다(되돌린 파일의 SHA-256 일치). 리뷰 대응 후 코드 기준. 중계가 레코드를 바꾸거나 넣지 않음(적용 기록은 남김): SC-G1A-09 4건 실패. 프록시가 치환하지 않음: SC-G1A-10 변조 경우 12건 실패. 프록시가 변조 기록만 남기고 값을 바꾸지 않음: 같은 12건이 서버 수신값 단언에서 실패. 인증 필터가 `/operations`를 건너뜀(M-1, M-2): SC-G1A-10 16건 실패. 프록시 `close()`가 소켓을 닫지 않음: 자원 해제 확인 1건 실패(`proxy worker did not stop`). 평문 커넥터의 루프백 지정 제거: f1c4d9b에서는 실패한 테스트가 없었고 `netstat`에서 평문 커넥터가 `0.0.0.0`에 바인딩됐다. 주소 설정 단언을 더한 뒤 같은 주입에서 주소 설정 확인 2건(M-1, M-2)이 실패했다 |
| 이전 실행 증거 | 2절의 JSSE 핸드셰이크 로그와 결함 주입은 커밋 a792ae1과 같은 코드로 실행한 증거이며 9682986, 5ae4e6f에서 다시 실행하지 않았다. `CrlConfigurationTest`는 9682986에서 추가한 테스트로, 이 증거에 포함되지 않는다 |

## 5. 실행 중 발견한 문제

첫 실행에서 SC-G1A-03이 통과로 나왔지만 클라이언트가 인증서를 보내지 않아 `certificate_required`로 거부된 것이었다. JSSE 기본 키 관리자가 서버가 알린 CA 목록에 없는 발급자의 인증서를 고르지 않았기 때문이다. 테스트 클라이언트가 지정한 인증서를 항상 보내도록 고치고, 인증서 전송 여부를 단언에 넣었다 (F1, 테스트 결함).

PR 리뷰에서 두 가지를 더 고쳤다.

- 거부 단언이 모든 `SSLException`을 거부 성공으로 봤다. 결함 주입으로 확인했다. 클라이언트의 신뢰 저장소를 서버 인증서를 서명하지 않은 다른 테스트 CA로 바꾸면, SC-G1A-02는 클라이언트 쪽 PKIX 실패(`PKIX path building failed`, 서버 도달 전 핸드셰이크 실패)인데도 수정 전 단언으로는 통과했고 수정 후 단언으로는 실패했다. 수정 후 실패는 협상 버전 단언에서 먼저 났다. 주입은 되돌렸다 (F1, 테스트 결함).
- 테스트 인증서를 만드는 keytool의 60초 제한 시간이 출력 읽기 때문에 동작하지 않았다. 출력을 파일로 받고, 표준 입력을 닫고, 시간 초과·인터럽트 시 프로세스를 종료하도록 고쳤다. 오류 메시지에서는 저장소 비밀번호를 가린다. 시간 초과와 인터럽트 경로는 실행하지 않았다.

M-2에서 고친 것: 첫 결함 주입에서 키 대조 제거가 SC-G1A-05·07로는 드러나지 않았다. 두 시나리오는 키 제거의 반영을 확인하는 것이어서 정상이지만, 확인 중에 일부 테스트만 등록하는 고객사의 키가 다른 테스트에 남아 결과가 실행 순서에 따라 달라질 수 있음을 발견했다. 테스트마다 그 키를 지우도록 고치고, 키 제거 무효화 주입을 더해 결함 주입 전체를 다시 실행했다 (F1, 테스트 결함).

리뷰에서 고친 것: 오류 디스패치 단위 테스트 `errorDispatch_isFiltered`는 디스패치 유형만 ERROR로 두고 오류 요청 URI 속성을 넣지 않았다. `OncePerRequestFilter`는 이 속성으로 ERROR 디스패치를 판단하므로(SRC-58) 오류 디스패치 건너뛰기를 주입해도 이 테스트는 통과했다. 컨테이너처럼 속성을 설정하도록 고치고 같은 주입으로 실패함을 확인했다 (F1, 테스트 결함).

2절은 수정 후 결과다.

## 6. 한계와 미검증

- 판정 근거는 로컬 Windows 실행이며, CI의 `poc-tests` 결과는 판정 근거에 넣지 않았다. SC-G1A-01 ~ 04의 첫 판정은 `poc-tests` Job(#32)을 추가하기 전에 했다.
- 테스트 클라이언트는 서버와 같은 JVM 프로세스에서 실행된다. 연결은 실제 TCP·TLS다.
- SC-G1A-02 ~ 04는 서버 쪽의 구체적인 거부 사유(PKIX 오류 내용)를 기록하지 않았고, 원인 구분은 2절의 전제 확인에 의존한다. SC-G1A-05의 서버 쪽 사유는 JSSE 핸드셰이크 로그(로컬 실행)로 확인했다.
- TLS 1.2 협상 시의 동작은 확인하지 않았다. 기대 alert는 TLS 1.3에서 관찰한 JSSE(25.0.5.1)의 동작이며 명세가 정한 값으로 확인한 것이 아니다. 협상 버전이나 JDK가 바뀌면 기대값을 다시 확인한다.
- keytool 실행의 시간 초과·인터럽트 처리는 실행으로 확인하지 않았다.
- CRL은 기동할 때 지정한 파일 하나다. 실행 중 CRL 갱신, nextUpdate 경과, 폐기 정보를 얻지 못할 때의 정책(T-27), OCSP는 확인하지 않았다.
- CRL 파일이 없거나 읽을 수 없을 때 실제 HTTPS 서버의 동작은 실행으로 확인하지 않았다. Tomcat `SSLUtilBase.getCRLs`가 파일을 열지 못하면 예외를 던지는 것은 소스로 확인했고(Tomcat 11.0.27), 그 예외로 서버 기동이 중단되는지는 확인하지 않았다.
- 세션 재개 때 TLS 계층이 인증서 폐기를 다시 확인하는지는 실행으로 확인하지 않았다(미검증). JSSE 소스로는 재개 판단이 상대 인증서의 존재만 확인한다(SRC-51, 소스 확인).
- SC-G1A-07의 재개 확인 중 JSSE 로그 근거는 로컬 실행에만 있다. CI에서는 인증서 선택 횟수로만 확인한다.
- 고객사 상태는 메모리 구성이다. 등록할 때의 DN 중복 확인과 등록은 원자적이지 않다. 상태 변경과 동시에 처리되는 요청의 순서, 여러 인스턴스 사이의 반영은 다루지 않았다.
- FR-AUTH-07·08은 토큰 기준 요구사항이다. 이번 시나리오는 인증서로 인증한 요청을 애플리케이션이 거부하는지만 확인했고, 토큰 발급·거부와 재활성화(FR-AUTH-08)는 다루지 않았다.

M-2:

- M-2는 TLS 단계에서 CA 체인·유효기간·폐기·KeyUsage·EKU를 확인하지 않는다. 인증 판단은 등록 키 대조 필터 하나에 달려 있다. 필터를 거치지 않는 경로가 없음은 컨트롤러가 없는 경로, `/error` 요청, Tomcat이 필터 체인 전에 404로 끝낸 요청의 실제 ERROR 디스패치(`/WEB-INF/web.xml`)로 확인했다. ASYNC 디스패치는 해당 경로가 없어 실행하지 않았다. REQUEST 디스패치 안에서 ERROR 디스패치가 중첩되면 `OncePerRequestFilter`는 필터 본문을 실행하지 않고 다음 필터로 넘긴다(SRC-58). Tomcat에서는 ERROR 디스패치가 REQUEST 처리 뒤에 따로 실행되는 것을 관찰했고, 중첩 디스패치는 실행하지 않았다. Tomcat이 처리 파이프라인 전에 거부하는 요청(예: `/%2e%2e/x`의 400)은 필터와 애플리케이션 모두 실행되지 않는다(저장소 밖 관찰 실험). 토큰 엔드포인트 등 다른 경로는 아직 없다.
- 기본 검증기 교체 후 남는 알고리즘 제약 중 실행으로 확인한 것은 인증서 서명 알고리즘과 서버 지원 서명 방식 목록의 대조뿐이다(SHA224withECDSA). JDK 비활성 알고리즘 설정의 키 길이·알고리즘 조건은 소스로만 확인했다(SRC-55). SHA1withECDSA 인증서는 수락된다. CertificateVerify 없이 Finished를 보내는 경우의 거부도 소스로만 확인했다(SRC-54).
- KeyUsage·EKU는 확인하지 않는다. 고객사 인증서에 이 확장을 요구할지는 정하지 않았다.
- 공개키를 비교하므로 같은 키로 만든 다른 인증서(DN·유효기간이 다른 인증서)도 수락된다. RFC 8705 2.2절은 등록된 인증서와의 일치를 말한다(SPEC-63 일부). 등록 대상(인증서 또는 공개키)은 U-30과 G2에서 다룬다.
- 유효기간은 애플리케이션의 시계로 확인한다. 고객사와 서버의 시계 차이 허용은 두지 않았다.
- 신뢰 관리자 클래스 지정은 Tomcat의 JSSE 구현 설정이다(SRC-53). OpenSSL 구현에서의 동작은 확인하지 않았다.
- SC-G1A-08(M-2)은 M-1과 같은 이유로 0-RTT 요청을 직접 보내지 않았다.

SC-G1A-09·10:

- 토큰 엔드포인트 부분은 실행하지 않았다. 이 PoC에 토큰 엔드포인트가 없다. M-1·M-2는 토큰 발급과 인증서 바인딩을 다루는 G3, M-3는 G4에서 실행한다.
- SC-G1A-09는 TLS 1.3에서 클라이언트 → 서버 방향의 레코드 하나에 대한 1바이트 변조와 직전 레코드 삽입만 실행했다. 레코드 삭제·순서 변경·절단, 서버 → 클라이언트 방향은 실행하지 않았다. 응답 무결성은 연구 대상이다(위협 모델 A3). 레코드 길이와 요청 길이의 차이(33)는 관찰값이며 그 구성은 확인하지 않았다.
- SC-G1A-10의 프록시는 고객사 인증서를 요청하지 않는다. 그래서 이 실행은 다음을 확인하지 않았다.
  - 프록시가 고객사와 mTLS를 맺어 고객사 인증서를 검증하는 구성. 고객사 쪽 연결에서 인증서 검증이 일어나지 않았고, 고객사 인증 실패가 프록시 단계에서 어떻게 처리되는지도 보지 않았다.
  - 프록시가 검증한 고객사 신원을 애플리케이션에 전달하고 애플리케이션이 그 신원으로 요청을 수락하는 구성. 관찰한 403은 고객사 신원이 애플리케이션에 전달되지 않아 생긴 인증 실패이며, 고객사가 인증된 상태에서 변조가 탐지되는지는 이 실행으로 알 수 없다.
  - 프록시가 고객사 인증서를 요청하든 하지 않든 M-1·M-2의 애플리케이션에는 프록시를 거친 고객사 신원을 받는 경로가 없다는 점은 같다(코드 확인). 다만 고객사 인증서를 요청하는 프록시 구성은 실행하지 않았다.
- SC-G1A-10은 무결성 결과를 관찰하지 못했다(검증 불충분, 2.3절). 프록시가 자기 인증서를 쓰는 구성과 평문 전달 구성만 실행했다. HAProxy, 고객사 신원 전달 구성은 실행하지 않았다(3.4절). 변조는 같은 길이 값의 치환이며, chunked 요청과 길이가 바뀌는 변조는 실행하지 않았다.
- 수신값 관찰에 쓴 Mockito 인라인 모의 객체는 JDK 25에서 에이전트를 동적으로 붙이며 경고를 남긴다. 이후 JDK에서 동적 에이전트가 막히면 테스트 구성을 바꿔야 한다.
- 테스트용 변조 중계와 프록시는 테스트와 같은 JVM에서 실행된다. 연결은 실제 TCP·TLS다.
- 테스트 전용 평문 커넥터의 실제 바인딩은 로컬 실행의 `netstat` 관찰로 확인했고 자동 테스트로 확인하지 않는다. 테스트는 커넥터의 주소 설정값만 단언한다. 바인딩을 동작으로 확인하려던 두 방법은 근거가 되지 않아 쓰지 않았다. 루프백이 아닌 주소(172.31.240.1)로 연결하면 연결 거부 대신 시간 초과가 났다. 다른 루프백 주소(127.0.0.2)로 연결하면 이 Windows 환경에서는 127.0.0.1에 바인딩한 소켓과 모든 주소에 바인딩한 소켓 모두 연결이 거부됐다(저장소 밖 실험). 기존 HTTPS 커넥터는 모든 주소(`0.0.0.0`)에 바인딩되며 이번 범위에서 바꾸지 않았다.
- `TlsRecordTamperingRelay`는 `close()`에서 리스너와 중계 중인 소켓을 모두 닫지만 작업 스레드의 종료를 기다리지 않고, 다음 구간 연결에 제한 시간을 두지 않는다. 대상이 같은 JVM의 루프백 서버이며 이번 범위에서는 바꾸지 않았다.
- 등록 공개키는 메모리 구성이다. 등록할 때의 중복 확인과 등록은 원자적이지 않고, 상태 변경과 동시에 처리되는 요청의 순서와 여러 인스턴스 사이의 반영은 다루지 않았다(M-1과 같음).
- SC-G1A-05의 반영 시간(SC-G2-05)은 측정하지 않았다.
