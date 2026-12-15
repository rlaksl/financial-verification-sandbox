# G1-a 애플리케이션 mTLS 종료 결과

기준일: 2026-12-15

관문 정의와 기대 결과는 [PoC 계획](plan.md) 5.1절, Issue는 #32다. 이 문서는 실행 결과만 기록한다.

## 1. 진행 범위

| 범위 | 상태 |
| --- | --- |
| 선행 확인: SPEC-64·65, 컨테이너의 클라이언트 인증서 설정 | 확인 ([명세·소스 분석 기록](../research/spec-source-analysis.md) 1.8절, 2.9절) |
| PoC 공통 골격 (`poc/`), 테스트 인증서 생성, M-1 리스너 | 구현 |
| M-1의 CRL 폐기 확인, PoC 실험용 고객사 상태 확인 | 구현 (3절) |
| SC-G1A-01 ~ 07 (M-1) | 실행 (2절). SC-G1A-01 ~ 04는 CRL 폐기 확인과 고객사 상태 확인을 더한 구성에서 다시 실행 |
| SC-G1A-08 (M-1) | 판정 (2절). 0-RTT 요청은 실행하지 않았고 핸드셰이크 관찰·소스·명세로 해당 없음으로 판정. 현재 M-1 SunJSSE 구성에 한함 |
| SC-G1A-01 ~ 08 (M-2), SC-G1A-09 ~ 12 | 미실행 |

관문 종합 판정은 하지 않는다. 필수 시나리오 일부만 실행했다.

## 2. 시나리오 판정 (M-1)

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

## 3. 구성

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

## 4. 재현 정보

| 항목 | 내용 |
| --- | --- |
| 커밋 | 실행 증거별 기준 커밋. a792ae1: `./gradlew clean test` 16건(`CrlConfigurationTest` 없음), JSSE 핸드셰이크 로그, 결함 주입. 9682986: `./gradlew clean test` 20건. 5ae4e6f: `./gradlew clean test` 20건(아래 결과 행) |
| 명령 | `poc/`에서 `./gradlew clean test` |
| 환경 | Windows 11 x64, Eclipse Temurin 25.0.5.1+2, Gradle 9.9.4 (Wrapper, 배포본 SHA-256 고정), Spring Boot 4.2.0, Apache Tomcat 11.0.27 (실행 로그 기준) |
| 결과 | 종료 코드 0. `G1aM1ScenarioTest` 7건, `CustomerStatusFilterTest` 7건, `CrlConfigurationTest` 4건, `ClientCertificateControllerTest` 2건 통과, 실패·건너뜀 0 (커밋 5ae4e6f와 같은 코드로 로컬 실행) |
| 증거 | Gradle 테스트 결과 XML의 표준 출력 `[evidence]` 줄 (시나리오, 핸드셰이크 완료 여부, 인증서 전송 여부, TLS 버전, 상태 코드, 거부 사유, 실패 원인). 판정 근거는 이 로컬 실행 산출물이며, CI의 `poc-tests` 결과는 넣지 않았다 |
| JSSE 핸드셰이크 로그 | 같은 명령에 환경 변수 `JAVA_TOOL_OPTIONS=-Djavax.net.debug=ssl:handshake`를 주고 SC-G1A-05·07만 실행했다. 테스트 세션의 핸드셰이크 값이 들어 있어 저장소에 넣지 않았다 |
| 이전 실행 증거 | 2절의 JSSE 핸드셰이크 로그와 결함 주입은 커밋 a792ae1과 같은 코드로 실행한 증거이며 9682986, 5ae4e6f에서 다시 실행하지 않았다. `CrlConfigurationTest`는 9682986에서 추가한 테스트로, 이 증거에 포함되지 않는다 |

## 5. 실행 중 발견한 문제

첫 실행에서 SC-G1A-03이 통과로 나왔지만 클라이언트가 인증서를 보내지 않아 `certificate_required`로 거부된 것이었다. JSSE 기본 키 관리자가 서버가 알린 CA 목록에 없는 발급자의 인증서를 고르지 않았기 때문이다. 테스트 클라이언트가 지정한 인증서를 항상 보내도록 고치고, 인증서 전송 여부를 단언에 넣었다 (F1, 테스트 결함).

PR 리뷰에서 두 가지를 더 고쳤다.

- 거부 단언이 모든 `SSLException`을 거부 성공으로 봤다. 결함 주입으로 확인했다. 클라이언트의 신뢰 저장소를 서버 인증서를 서명하지 않은 다른 테스트 CA로 바꾸면, SC-G1A-02는 클라이언트 쪽 PKIX 실패(`PKIX path building failed`, 서버 도달 전 핸드셰이크 실패)인데도 수정 전 단언으로는 통과했고 수정 후 단언으로는 실패했다. 수정 후 실패는 협상 버전 단언에서 먼저 났다. 주입은 되돌렸다 (F1, 테스트 결함).
- 테스트 인증서를 만드는 keytool의 60초 제한 시간이 출력 읽기 때문에 동작하지 않았다. 출력을 파일로 받고, 표준 입력을 닫고, 시간 초과·인터럽트 시 프로세스를 종료하도록 고쳤다. 오류 메시지에서는 저장소 비밀번호를 가린다. 시간 초과와 인터럽트 경로는 실행하지 않았다.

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
