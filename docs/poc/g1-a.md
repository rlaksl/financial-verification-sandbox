# G1-a 애플리케이션 mTLS 종료 결과

기준일: 2026-12-15

관문 정의와 기대 결과는 [PoC 계획](plan.md) 5.1절, Issue는 #32다. 이 문서는 실행 결과만 기록한다.

## 1. 진행 범위

| 범위 | 상태 |
| --- | --- |
| 선행 확인: SPEC-64·65, 컨테이너의 클라이언트 인증서 설정 | 확인 ([명세·소스 분석 기록](../research/spec-source-analysis.md) 1.8절, 2.9절) |
| PoC 공통 골격 (`poc/`), 테스트 인증서 생성, M-1 리스너 | 구현 |
| SC-G1A-01 ~ 04 (M-1) | 실행 (2절) |
| SC-G1A-01 ~ 04 (M-2), SC-G1A-05 ~ 12 | 미실행 |

관문 종합 판정은 하지 않는다. 필수 시나리오 일부만 실행했다.

## 2. 시나리오 판정 (M-1)

| 시나리오 | 판정 상태 | 관찰 결과 | 테스트 |
| --- | --- | --- | --- |
| SC-G1A-01 | 통과 | TLS 1.3 핸드셰이크 후 HTTP 200. 애플리케이션이 요청 속성에서 취득한 인증서의 주체 DN을 응답했고 테스트가 만든 인증서의 DN과 일치 | `scG1a01_validCertificate_isObtainedByApplication` |
| SC-G1A-02 | 통과 | 거부. 서버가 TLS 핸드셰이크 단계에서 `certificate_required` alert로 연결을 끊었고 애플리케이션 필터에 요청이 도달하지 않음. TLS 1.3에서는 클라이언트의 `startHandshake()`가 먼저 끝나므로 클라이언트는 첫 읽기에서 alert를 받는다 | `scG1a02_noCertificate_isRejectedBeforeApplication` |
| SC-G1A-03 | 통과 | 거부. 클라이언트가 인증서를 보냈고 서버가 `certificate_unknown` alert로 끊음. 애플리케이션 도달 없음 | `scG1a03_certificateFromUntrustedCa_isRejected` |
| SC-G1A-04 | 통과 | 거부. 신뢰하는 CA가 서명한 만료 인증서를 보냈고 서버가 `certificate_unknown` alert로 끊음. 애플리케이션 도달 없음 | `scG1a04_expiredCertificate_isRejected` |

- 거부 단언은 협상 버전이 TLS 1.3이고, 응답·애플리케이션 도달이 없고, 서버가 보낸 alert(JSSE 메시지 `Received fatal alert: <이름>`)가 시나리오별 기대값과 같은지 확인한다. 클라이언트 쪽에서 난 TLS 실패는 이 단언을 통과하지 못한다.
- SC-G1A-03과 04는 같은 alert라서 alert만으로 원인이 구분되지 않는다. 테스트가 전제를 따로 확인한다. SC-G1A-03 인증서는 SC-G1A-01과 같은 DN이고 유효기간 안이며, 신뢰하지 않는 CA만 검증된다. SC-G1A-04 인증서는 신뢰하는 CA로 검증되고 만료됐다. SC-G1A-01이 대조군이다.
- 애플리케이션 도달 여부는 테스트 전용 서블릿 필터의 요청 수로 확인했다.

## 3. 구성

| 항목 | 내용 |
| --- | --- |
| 리스너 | Spring Boot 내장 Tomcat이 TLS를 직접 종료한다 (D-X74). `server.ssl.client-auth=need` → Tomcat `certificateVerification=required` (SRC-43, SRC-44) |
| 신뢰 저장소 | 고객사 CA 인증서 하나만 둔다. JDK 기본 CA 목록은 쓰지 않는다 |
| 인증서 | 테스트 실행 중 JDK keytool로 임시 폴더에 생성하고 실행이 끝나면 삭제한다. EC P-256, SHA256withECDSA (D-X75). 고객사 인증서는 `eku=clientAuth`, 서버 인증서는 `localhost`·`127.0.0.1` SAN |
| 테스트 클라이언트 | 같은 JVM에서 SSLSocket으로 실제 TCP·TLS 연결을 만들고 HTTP/1.1 요청을 보낸다. 서버 인증서와 호스트 이름을 검증한다. 서버가 알린 CA 목록과 관계없이 지정한 인증서를 보낸다 |
| TLS 버전 | 고정하지 않았다. 협상 결과는 모든 시나리오에서 TLS 1.3 |
| 확장 방식 | E1 (Spring Boot 설정 속성과 SSL 번들). 교체한 기본 검증기 없음 |

M-1의 주체 DN 대조(tls_client_auth, SRC-09)는 이번 범위에서 구현하지 않았다. 토큰 엔드포인트와 함께 다룬다.

## 4. 재현 정보

| 항목 | 내용 |
| --- | --- |
| 커밋 | 이 문서를 추가한 커밋 |
| 명령 | `poc/`에서 `./gradlew clean test` |
| 환경 | Windows 11 x64, Eclipse Temurin 25.0.5.1+2, Gradle 9.9.4 (Wrapper, 배포본 SHA-256 고정), Spring Boot 4.2.0, Apache Tomcat 11.0.27 (실행 로그 기준) |
| 결과 | 종료 코드 0. `G1aM1ScenarioTest` 4건, `ClientCertificateControllerTest` 2건 통과, 실패·건너뜀 0 (5절의 리뷰 대응 후 실행) |
| 증거 | Gradle 테스트 결과 XML의 표준 출력 `[evidence]` 줄 (시나리오, 핸드셰이크 완료 여부, 인증서 전송 여부, TLS 버전, 상태 코드, 실패 원인). 판정 근거는 이 로컬 실행 산출물이며, CI의 `poc-tests` 결과는 넣지 않았다 |

## 5. 실행 중 발견한 문제

첫 실행에서 SC-G1A-03이 통과로 나왔지만 클라이언트가 인증서를 보내지 않아 `certificate_required`로 거부된 것이었다. JSSE 기본 키 관리자가 서버가 알린 CA 목록에 없는 발급자의 인증서를 고르지 않았기 때문이다. 테스트 클라이언트가 지정한 인증서를 항상 보내도록 고치고, 인증서 전송 여부를 단언에 넣었다 (F1, 테스트 결함).

PR 리뷰에서 두 가지를 더 고쳤다.

- 거부 단언이 모든 `SSLException`을 거부 성공으로 봤다. 결함 주입으로 확인했다. 클라이언트의 신뢰 저장소를 서버 인증서를 서명하지 않은 다른 테스트 CA로 바꾸면, SC-G1A-02는 클라이언트 쪽 PKIX 실패(`PKIX path building failed`, 서버 도달 전 핸드셰이크 실패)인데도 수정 전 단언으로는 통과했고 수정 후 단언으로는 실패했다. 수정 후 실패는 협상 버전 단언에서 먼저 났다. 주입은 되돌렸다 (F1, 테스트 결함).
- 테스트 인증서를 만드는 keytool의 60초 제한 시간이 출력 읽기 때문에 동작하지 않았다. 출력을 파일로 받고, 표준 입력을 닫고, 시간 초과·인터럽트 시 프로세스를 종료하도록 고쳤다. 오류 메시지에서는 저장소 비밀번호를 가린다. 시간 초과와 인터럽트 경로는 실행하지 않았다.

2절은 수정 후 결과다.

## 6. 한계와 미검증

- 판정 근거는 로컬 Windows 실행이다. CI의 `poc-tests` Job(#32)은 이 판정 이후에 추가했으며, 그 실행 결과는 이 표의 근거에 넣지 않았다.
- 테스트 클라이언트는 서버와 같은 JVM 프로세스에서 실행된다. 연결은 실제 TCP·TLS다.
- 서버 쪽의 구체적인 거부 사유(PKIX 오류 내용)는 기록하지 않았다. 원인 구분은 2절의 전제 확인에 의존한다.
- TLS 1.2 협상 시의 동작은 확인하지 않았다. 기대 alert는 TLS 1.3에서 관찰한 JSSE(25.0.5.1)의 동작이며 명세가 정한 값으로 확인한 것이 아니다. 협상 버전이나 JDK가 바뀌면 기대값을 다시 확인한다.
- keytool 실행의 시간 초과·인터럽트 처리는 실행으로 확인하지 않았다.
