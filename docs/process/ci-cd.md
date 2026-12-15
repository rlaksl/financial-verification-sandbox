# CI/CD와 DevSecOps

기준일: 2026-12-15

도구 선택은 각 단계 도입 시 결정한다 (U-34). 비밀값 검사 도구는 Betterleaks로 결정했다 (D-O24, [ADR-0001](../adr/0001-secret-scanning-betterleaks.md)). CD는 기술 선택과 배포 구조가 확정된 이후에 설계한다.

## 1. 단계별 CI

| 단계 | 추가 검사 | 시점 |
| --- | --- | --- |
| 1 | PR 제목 형식, 비밀값 검사 (D-O26) | Phase 0 |
| 2 | 빌드, 단위 테스트, 의존성 취약점 검사 | 첫 코드 |
| 3 | Testcontainers 통합 테스트, PoC 시나리오 테스트, 확장 회귀 테스트 | Phase 1 (해당 기능을 처음 구현할 때) |
| 4 | 아키텍처 검증 | 정식 모듈 생성 시 |
| 5 | 정적 분석, 코드 스타일 검사 | v0.1 착수 |
| 6 | 버전별 보안 테스트 | v0.1부터 |
| 별도 | 성능 측정, 장시간 장애 실험, 다중 인스턴스 재현, AI 리뷰 비교 실험 | 수동 실행 또는 예약 |

| 구분 | 원칙 |
| --- | --- |
| 필수 상태 검사 | 단계가 추가되면 Rulesets의 필수 검사 목록에 반영한다. CI가 실패하면 병합할 수 없다 |
| PR CI에 포함하는 장애 테스트 | 재시작, 연결 차단처럼 결정적으로 재현되는 핵심 장애 대응 테스트 |
| 별도 워크플로 | 공유 러너에서 측정값이 흔들리거나 오래 걸리는 실험. 결과는 실행 환경 정보와 함께 산출물로 남긴다 |
| PoC 테스트 (`poc-tests`) | `ci.yml`의 Job으로 `poc/`의 Gradle 테스트를 실행한다(3단계의 PoC 시나리오 테스트). 검증 대상이 PR의 코드이므로 다른 Job과 달리 PR 체크아웃을 빌드·실행하며, Secret을 주지 않는다. 기본 토큰은 Workflow 권한(`contents: read`)으로 제한되고, checkout과 setup-java가 입력 기본값으로 받는다(소스 확인, 실제 인증 요청에 쓰였는지는 미확인). checkout은 자격 증명을 저장하지 않고(`persist-credentials: false`), Gradle을 실행하는 단계에는 토큰을 넘기지 않는다. Java는 D-X04의 Temurin 버전으로 고정한다. 실행 전에 Gradle Wrapper를 확인한다. Gradle은 설정 파일을 `java.util.Properties`로 읽어 같은 설정을 여러 표기로 받으므로(소스 확인), 주석과 빈 줄을 뺀 설정 전체가 D-X04의 Gradle 9.9.4용으로 허용한 내용과 정확히 같아야 한다. 줄 잇기와 CR 문자는 거부한다. `distributionSha256Sum`과 Wrapper JAR는 services.gradle.org가 공개한 체크섬과 같아야 한다. `gradlew` 스크립트는 검사하지 않고 리뷰로 확인한다. 이 Job은 PR 코드를 실행하므로 이 확인은 보안 경계가 아니라 D-X04 준수 확인이다. 테스트가 끝나면 결과 XML에서 실제로 실행된 테스트(건너뛴 것 제외)가 1건 이상인지 확인한다. 테스트 소스가 없거나 모든 테스트를 건너뛰어도 Gradle 빌드는 성공하기 때문이다. 두 확인 단계의 거부 경로는 로컬 수동 실행으로만 확인했고 커밋된 회귀 테스트는 없다(H-40). 테스트 결과 XML은 테스트가 실패해도 산출물로 30일 보관한다. 의존성 검증(Gradle dependency verification)은 쓰지 않는다. 실제 PR(#35)에서 성공을 확인한 뒤 저장소 소유자가 필수 상태 검사로 등록했다(2026-12-15, Ruleset API 재조회로 확인, git-workflow.md). 실패 시의 병합 차단은 실행으로 확인하지 않았다 |
| 커밋 전 로컬 검사 | 공개 저장소에서는 CI 실패만으로 비밀값 공개를 막을 수 없으므로 커밋 전 비밀값 검사를 필수 작업 규칙으로 한다 (D-O25). 로컬 Hook은 우회할 수 있으므로 CI 비밀값 검사를 필수 상태 검사로 함께 둔다 (D-O26). CI는 Hook 실행 자체를 강제하지 않으며, Hook을 거치지 않은 변경도 병합 전에 다시 검사한다. CI는 이미 Push된 비밀값을 보호하지 못하며, 노출된 비밀값은 폐기·교체한다 |

## 2. GitHub Actions 보안

| 항목 | 규칙 |
| --- | --- |
| 워크플로 토큰 권한 | 기본은 읽기 전용. 필요한 Job에만 필요한 권한을 명시한다 |
| 외부 Actions | 커밋 SHA 고정을 기본으로 검토한다. 버전 갱신은 별도 PR |
| Secrets | 필요한 Job에서만 참조하고 로그에 출력하지 않는다. PR CI는 가능한 한 Secret 없이 동작하게 설계한다 |
| 외부 PR·Fork | Secret 없이 실행되는 방식으로 처리한다 |
| pull_request_target | 사용하지 않는 것을 기본으로 한다. 사용할 경우 신뢰하지 않는 PR 코드를 Secret이 있는 맥락에서 실행하지 않는다. 예외는 Claude 리뷰 Workflow 하나이며 4절의 조건을 따른다 (D-O35) |
| AI 리뷰 프롬프트 주입 | PR 내용(코드, 주석, 설명)은 신뢰하지 않는 입력으로 취급한다. 리뷰 도구에는 댓글 작성 외의 쓰기 권한을 주지 않는다. GitHub에는 댓글만 허용하는 권한이 없어 `pull-requests: write`가 필요한 경우, 모델을 호출하지 않고 Secret이 없는 게시 Job에만 준다 (D-O35) |
| Workflow 변경 | 단독 PR로 하고, 권한·Secret·트리거 변경 내역을 PR의 보안 영향에 적는다 |
| Timeout | 모든 Job에 실행 시간 상한을 둔다 |
| 필수 검사 우회 방지 | Rulesets 우회 목록을 비운다. 필수 검사 이름을 바꿀 때는 git-workflow.md의 전환 순서를 따른다 |
| 의존성 갱신 | 자동 갱신 PR도 같은 CI와 리뷰 절차를 거친다 |

이 규칙은 NFR-SEC-16(인증 경계별 최소 권한)의 CI/CD 경계 적용이다.

## 3. 비밀값 검사 실행 (D-O24 ~ D-O26)

| 항목 | 방법 |
| --- | --- |
| 설치 (macOS arm64, Linux x86_64) | `scripts/install-betterleaks.sh`. gh 2.93.0 이상을 확인하고(이전 버전은 증명 조회 요청에 Authorization 헤더를 TUF 미러로 보낸다, GHSA-8xvp-7hj6-mcj9), ADR-0001의 G0 ~ G3를 모두 통과해야 저장소 밖(`~/.cache/fvs-tools/betterleaks-1.10.1/`)에 설치한다. 설치한 실행 파일의 SHA-256을 출력한다. 다른 위치는 `--dest`와 `BETTERLEAKS_BIN`으로 지정 |
| 설치 (Windows x64) | 설치 스크립트는 지원하지 않는다. `betterleaks_1.10.1_windows_x64.zip`을 G0 ~ G3와 같은 관문(cosign 릴리스 증명, `checksums.txt` Sigstore 서명, ZIP SHA-256 대조, ZIP 릴리스 증명)으로 수동 검증한 뒤 `betterleaks.exe`를 저장소 밖에 둔다. 기본 위치는 `~/.cache/fvs-tools/betterleaks-1.10.1/betterleaks.exe`이고, 다른 위치는 `BETTERLEAKS_BIN`으로 지정한다. Hook과 검사 스크립트는 Git Bash에서 실행한다 |
| 실행 파일 무결성 | `scripts/secret-scan.sh`에 플랫폼별 기대 SHA-256을 고정하고 사용 전마다 대조한다. 고정값은 배포 파일(압축 파일)이 아니라 압축을 푼 실행 파일의 해시다. darwin_arm64는 ADR-0001 실행 기록의 값이다. windows_x64는 관문을 통과한 공식 배포 ZIP에서 꺼낸 `betterleaks.exe`의 해시다. 그 ZIP의 해시(`53d4b37635a999992fb8e1d79f8215279315cbb3b4139314289b69407e79143d`)는 서명된 `checksums.txt`와 대조할 수 있으며 고정값과는 다른 값이다. linux_x64는 관문을 통과한 공식 배포 tar.gz(해시 `c174b42d7aa60caf58c0c3e555c0e4bed01fe6b0d99a412bce777b5af4ce913e`)에서 Windows로 꺼낸 `betterleaks`의 해시이며, Windows에서는 실행하지 않았다. Linux에서의 실제 실행은 CI 첫 실행에서 확인한다. 그 밖의 플랫폼은 검사를 거부한다. 실행 파일 옆의 해시 파일은 신뢰하지 않는다. 고정값 변경은 보안 영향 있음으로 PR에 적는다 |
| 검사 | `scripts/secret-scan.sh staged` (staged 변경분), `scripts/secret-scan.sh history` (모든 ref의 전체 이력), `scripts/secret-scan.sh history --rev <SHA>` (ref에 연결되지 않은 커밋 추가). 공통 설정 `.betterleaks.toml`을 명시적으로 지정하고, 사용 전마다 버전과 SHA-256을 대조한다 |
| 종료 코드 | 0 통과, 3 탐지, 2 검사·설정 오류. 0 이외는 모두 실패다. 종료 코드는 파이프라인이 아니라 검사 프로세스에서 직접 받는다 |
| 탐지 제외 | 신뢰된 `.betterleaks.toml`로만 관리한다 (D-O34). 검사 대상의 허용 주석은 적용하지 않는다(`--ignore-gitleaks-allow`). 무시 파일(`.gitleaksignore`, `.betterleaksignore`)은 두 경우에 스캐너를 실행하지 않고 종료 코드 2로 실패한다. 첫째, 저장소 루트나 실행 디렉터리의 작업 트리에 있는 경우다. 파일 시스템이 그 이름으로 여는 항목이 있으면 거부하므로, 대소문자를 구분하지 않는 파일 시스템에서는 대소문자가 다른 이름도 거부한다. 둘째, 추적 중인 경우다. 인덱스의 어느 위치에 있든 이름의 ASCII 대소문자를 구분하지 않고 대조해 거부한다. 로캘 설정과 Git의 pathspec 환경 변수에 의존하지 않도록 추적 파일 이름을 직접 비교하고, 목록을 읽지 못하면 검사 실패로 처리한다. 이 통제를 끄는 옵션은 없으며, 무시 파일을 제거해야 검사가 진행된다. 과거 이력에만 남은 무시 파일은 스캐너가 읽지 않으므로 거부하지 않는다. 허용 주석과 무시 파일 외의 수단은 이 통제의 범위가 아니며, pathspec 외의 Git 환경 변수가 주는 영향은 다루지 않는다. 실행으로 확인한 환경과 미검증 범위는 D-O34에 적는다 |
| Hook 설치 | 클론마다 한 번 `git config --local core.hooksPath scripts/hooks`. 전역 설정은 쓰지 않으며 별도 설치 스크립트는 두지 않는다. pre-commit은 staged 변경분과 기존 전체 이력을, pre-push는 전체 이력과 실제 전송 대상 커밋(표준 입력의 로컬 SHA, 삭제 제외)을 검사한다. 입력 형식 오류나 검사 실패는 Push를 차단한다 |
| Hook 해제 | `git config --local --unset core.hooksPath` |
| Hook 확인·복구 | `git config --show-origin --get core.hooksPath`로 값과 위치를 확인한다. 값이 다르거나 전역 설정에서 온 경우 로컬 값을 다시 지정한다 |
| Hook 미설치·미적용 | `core.hooksPath` 미설정, Hook 파일이 없는 브랜치, `--no-verify` 사용 등으로 Hook이 실행되지 않으면 같은 검사를 수동으로 실행해야 한다. 커밋 전 `staged`와 `history`, Push 전 `history`와 전송할 커밋의 `--rev`. 검사 스크립트가 없는 브랜치에서는 검증된 실행 파일을 `.betterleaks.toml`과 함께 직접 실행한다 (D-O25). 직접 실행할 때에도 탐지 제외 정책을 적용한다 (D-O34): `--ignore-gitleaks-allow`를 주고, 실행 전에 저장소 루트와 실행 디렉터리에 무시 파일이 없고 추적 중인 무시 파일도 없는지 확인한다. 있으면 검사 실패로 본다 |
| D-O28 예외 | 2026-11-28에 종료했다(#9). PR의 비밀값 검사는 필수 CI가 맡는다. 종료 후에도 D-O25의 커밋 전·Push 전 검사 의무와 Hook이 실행되지 않을 때의 수동 검사 의무는 유지하며, 이 종료를 Hook 우회 허용으로 해석하지 않는다 |
| Hook의 한계 | `--no-verify`, 설정 해제로 우회할 수 있다. Hook 스크립트는 저장소 파일이므로 브랜치를 바꾸면 그 브랜치의 Hook이 실행된다. Hook·검사 스크립트 변경은 보안 영향 있음으로 PR에 적는다. CI는 Hook 실행을 강제하지 않고, Push된 변경을 병합 전에 다시 검사한다. 이미 Push된 비밀값은 보호하지 못한다 (1절) |
| 검사 설정 신뢰 | PR이 `.betterleaks.toml`이나 검사 스크립트를 바꿔 검사를 약화할 수 있다. PR 이벤트에서 CI는 base 커밋의 검사·설치 스크립트, `.betterleaks.toml`, `check-docs.py`와 테스트 코드를 쓰고, 검사 대상은 PR 체크아웃과 전체 Git 이력이다. `secret-scan.sh`에는 신뢰된 `--config`를, `check-docs.py`에는 검사 대상 `--root`를 지정한다. main Push에서는 해당 Push 커밋을 기준으로 한다. 검사 스크립트·설정을 바꾸는 PR은 병합 전 CI에서 새 버전으로 검증되지 않으므로 로컬 테스트 증거로 확인한다. Workflow 파일 자체의 변경은 이 방식으로 막지 못하며, Workflow 단독 PR 규칙과 저장소 소유자 검토에 의존한다 (D-O33). 검사 대상 안의 허용 주석과 무시 파일은 위 "탐지 제외"로 따로 막는다 (D-O34) |

## 4. Claude 리뷰 Workflow (D-O35)

`ci.yml`과 분리한 전용 Workflow로 구성한다. 리뷰 동작은 [ai-review.md](ai-review.md) 6절에 있다. Workflow 파일은 `.github/workflows/claude-review.yml`이다. 아래는 이 Workflow가 지켜야 할 조건이다. GitHub에서의 실제 동작은 라벨 기반 실행으로 바꾸기 전의 자동 실행에서 정상 경로만 확인했다(#31, #35, ai-review.md 6절). 라벨 기반 실행 조건과 concurrency 그룹 분리(H-41)는 GitHub에서 확인하지 않았다. 실패 경로, 재실행, main 외 실행의 Environment 거부, `pull_request_target`의 파일 단위 허용은 미검증이다.

| 항목 | 조건 |
| --- | --- |
| 트리거 | `pull_request_target`의 `labeled`와 수동 실행 `workflow_dispatch`만 쓴다. 리뷰 Job은 저장소 소유자가 `ai-review` 라벨을 붙였을 때만 실행하고, 라벨 이름과 붙인 사람은 Workflow 조건에서만 확인한다. 라벨 이벤트의 head SHA를 스크립트에 넘기고, 스크립트는 그 SHA가 없거나 PR의 현재 head와 다르면 모델을 호출하지 않고 건너뛴다. PR 생성, Ready for review, 추가 Push로는 실행하지 않는다 (H-41). 수동 시험 단계는 두지 않는다 (H-36). 댓글 이벤트는 받지 않는다 |
| 이벤트 허용 범위 | GitHub는 공개 저장소의 `pull_request_target`을 기본 차단한다고 안내한다(명세 확인). 이 Workflow 파일에만 허용하고 저장소 전체의 제한은 풀지 않는다. 이벤트 정책은 저장소 소유자가 설정한다. 파일 단위로 허용할 수 없으면 전체에 허용하지 않고 결정을 요청한다 |
| 실행 코드 | main을 체크아웃해 실행한다. PR은 Git 객체로만 가져와 텍스트로 읽고, 체크아웃하거나 빌드·실행하지 않는다 |
| 리뷰 Job | `contents: read`, `pull-requests: read`. Environment `claude-review`(main만 허용)를 쓰고, API Key는 모델 호출 단계의 환경 변수로만 전달한다. 패키지 설치 단계에는 전달하지 않는다 |
| 게시 Job | `contents: read`, `pull-requests: write`. API Key와 Environment를 쓰지 않는다. 리뷰 Job의 결과를 신뢰하지 않고 다시 검증한다 |
| 결과 전달 | 리뷰 결과는 같은 실행의 Artifact(보관 1일)로 게시 Job에 넘긴다. Job output을 step에서 쓰면 값이 로그에 출력되므로 결과 자체는 output으로 넘기지 않는다. Artifact 이름에는 실행 시도 번호를 넣고, 리뷰 Job은 업로드에 성공했을 때만 Artifact ID를 output으로 넘긴다. 게시 Job은 그 ID로만 내려받으며, ID가 없으면 내려받지 않는다(ID 없이 실행하면 Action이 실행의 모든 Artifact를 받는다, 소스 확인). 다운로드가 실패하면 다이제스트 불일치처럼 파일이 남았더라도 읽지 않는다. ID가 없거나 다운로드가 실패하면 리뷰 미완료로 게시하므로, 새 리뷰가 실패했을 때 이전 시도의 결과가 게시되지 않는다. 게시 Job만 다시 실행하면 다시 실행하지 않은 리뷰 Job의 output이 유지된다(명세 확인). 이때 이전 시도의 Artifact를 ID로 받을 수 있는지는 미확인이며, 받지 못하면 미완료로 게시한다. Artifact는 저장소 읽기 권한으로 내려받을 수 있다(명세 확인. 공개 저장소에서 그 범위는 문서에 없어 미확인). 담기는 것은 리뷰 Job에서 형식·길이 검증과 비밀값 가림을 마친 결과뿐이며, 게시 Job의 검증으로 더 줄어드는 내용은 없다(단위 테스트). 모델 입력과 응답 원문은 담지 않는다. PR이 닫히거나 새 커밋이 생겨 게시하지 않은 결과도 보관 기간 동안 남는다. 결과 파일이 없으면 게시 Job은 리뷰 미완료로 게시한다 |
| 의존성 | 공식 Anthropic Python SDK. `scripts/claude-review-requirements.txt`에 버전과 SHA-256을 고정하고 `--require-hashes`로 설치한다 |
| 중복 실행 | 리뷰할 수 있는 실행(리뷰 Job의 실행 조건을 만족하는 라벨 이벤트, 수동 실행)만 PR마다 같은 concurrency 그룹을 쓰고, 새 실행이 이전 실행을 취소한다. 다른 라벨 이벤트로 생긴 실행은 실행마다 다른 그룹을 써서 리뷰를 취소하지 않는다. 그룹의 조건과 리뷰 Job의 실행 조건은 같게 유지한다 (H-41). 취소한 실행의 비용은 발생할 수 있다 |
| 필수 검사 | 등록하지 않는다 (D-O09) |

남는 위험: 프롬프트 주입으로 거짓 지적이나 지적 누락이 생길 수 있다. 모델에 도구가 없고 게시 내용을 다시 검증하므로 영향은 리뷰 내용에 한정되도록 설계했으며, 실제 주입 시험은 하지 않았다. `pull-requests: write`는 PR 수정과 닫기도 허용하므로 게시 Job은 main의 코드만 실행한다.
