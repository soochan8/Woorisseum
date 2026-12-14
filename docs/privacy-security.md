# 개인정보 보호 구현과 운영 절차

기준: 2026-12-09. 이 문서는 구현 범위와 실제 서버 적용 상태를 구분한다.

## 데이터가 이동하는 경로

- 캡처 사진 → Android의 기기 내 ML Kit / iOS Vision → 기기 내 후보 추출 → 사용자가 저장한 항목만 공동 지출 RPC로 전송한다.
- 캡처 사진·OCR 원문을 외부 AI나 Supabase에 업로드하지 않는다. OCR SDK의 진단 정보 처리는 각 플랫폼 SDK 정책을 따른다.
- 카드 실적·혜택 자료는 기기에서 첨부·직접 입력·확인한다. 자동 AI 해석 기능과 외부 AI 호출 코드는 제거했다. 카드 뒷번호 매칭은 기기에서 처리한다.
- 카드 전체 번호·CVC·비밀번호를 입력받는 필드는 없다. 카드 매칭용 선택 정보는 숫자 네 자리로 검증한다.

## 서버 암호화 — SQL 적용 필요

[개인정보 암호화 마이그레이션](../supabase/migrations/20261209000300_private_data_encryption.sql)은 다음을 보호한다.

| 위치 | 암호화 대상 |
| --- | --- |
| 공동 카드 | 뒷번호, 카드 별칭, 소유자 이름 스냅샷 |
| 공동 지출 | 사용처, 메모, 지출자 이름, 당시 카드 별칭·소유자 이름 |
| 금융 재시도 기록 | 요청 JSON·결과 JSON 전체 |
| 사용 종료한 과거 캡처 분석 결과 | 남아 있는 결과 JSON |

- Vault에서 서버 생성 키를 보관하고 pgcrypto PGP AES-256/MDC로 암호화한다. 무작위 salt를 사용하며 레코드·필드 문맥을 복호화 후 검증한다.
- 암호화는 테이블 쓰기 전 트리거에서 처리한다. 기존 레코드를 한 트랜잭션으로 변환하고 ID·revision·과거 요청의 재시도 결과를 유지한다.
- 복호화는 구성원·공간 권한을 검증하는 기존 RPC 내부에서 수행한다. 앱에는 암호화 키·범용 복호화 API를 제공하지 않는다. RLS와 기존 멤버십 검증을 유지한다.
- **종단간 암호화가 아니다.** 서버 운영자와 Vault 권한을 가진 관리자는 복호화할 수 있다. `service_role` 키를 앱·Git·로그에 넣지 않는다.
- 날짜·금액·카드사·관계 ID·분류·태그 등 조회용 필드는 열 단위 암호화 대상이 아니다. 프로필·장보기·고정지출 등 다른 데이터 전체를 암호화했다는 의미도 아니다. 해당 데이터는 인증·RLS·플랫폼 저장 보호 범위다.

### Supabase에서 적용하기

1. SQL Editor의 새 Query, Role=`postgres`에서 위 마이그레이션 **전체**를 실행한다. 앞선 `20261209000200_expense_spender_override.sql`까지 적용된 상태여야 한다.
2. 마지막 결과가 `card_fields_encrypted=true`, `app_can_read_key=false`, `anon_can_write=false`인지 확인한다. 키나 뒷번호 원문을 SELECT해서 채팅에 붙이지 않는다.
3. 과거 `analyze-card-terms` Edge Function을 배포했다면 대시보드에서 삭제한다. 삭제 대신 [410 차단 함수](../supabase/functions/analyze-card-terms/index.ts)로 교체할 수도 있다. 저장소만 변경해도 이미 배포된 함수가 사라지지는 않는다.
4. Supabase Secrets에서 사용을 중단한 `GEMINI_FREE_API_KEY`, `GEMINI_FREE_PROJECT_CONFIRMED`를 삭제하고, 발급처에서도 미사용 키를 폐기한다. 실제 다른 함수가 쓰는 키는 먼저 사용처를 확인한다.
5. 부부의 두 기기에서 카드 조회·지출 등록/수정·앱 재실행을 확인한다. 현재 검증은 임시 PostgreSQL과 시뮬레이터/에뮬레이터 기준이며, 실제 프로젝트 Vault 적용·두 실기기 검증은 별도다.

SQL은 외부 유료 AI 서비스를 추가하지 않는다. Vault/pgcrypto 사용도 기존 Supabase 프로젝트의 리소스·요금제 한도 안에서 실행한다.

## 기기 저장

- Android: Android Keystore의 AES-256-GCM. 잠금 해제 상태 필수 옵션은 [Android 공식 주의사항](https://developer.android.com/reference/android/security/keystore/KeyGenParameterSpec.Builder#setUnlockedDeviceRequired(boolean))에 따라 Android 15 이상에만 적용해 12~14의 키 삭제 버그를 피한다. iOS: Keychain의 `WhenUnlockedThisDeviceOnly` 키, CommonCrypto AES-256-CBC와 독립 HMAC-SHA256 키를 사용한 Encrypt-then-MAC.
- 카드 뒷번호·별칭·소유자 이름, 지출의 사용처·메모·이름/카드 스냅샷, 재전송 JSON, 카드 공유 요청 JSON, 카드 자료 링크·조건 JSON·첨부 파일명을 암호화한다.
- 원본 카드 자료 사진도 암호화한다. 기존 사진은 앱 DB를 열거나 자료 저장소를 사용할 때 식별자를 유지하며 원자적으로 교체한다. 암호문 훼손은 평문으로 오인해 덮어쓰지 않는다.
- DB의 기존 민감 열은 열 때 한 트랜잭션으로 변환한다. 키 오류 시 기존 기록을 지우거나 새 키로 덮어쓰거나 평문으로 우회하지 않는다.
- Android 클라우드 백업·기기 전송 제외, iOS Application Support의 백업 제외를 적용한다. iOS 카드 자료 파일에는 `NSFileProtectionComplete`를 적용한다.
- Room DB 전체를 암호화한 것은 아니다. 금액·날짜·식별자와 다른 기능 데이터에는 기존 OS 샌드박스 보호가 적용된다. 화면 표시·처리 중에는 필요한 평문이 메모리에 존재한다.

## 키·복구·이전 데이터 주의

- Vault의 `woorisseum_data_key_v1`을 삭제하거나 임의 교체하지 않는다. 키가 없으면 암호문을 복구할 수 없다. DB 복구 시 Vault 키의 복원도 함께 확인한다. 키 회전은 이전 키로 복호화 후 새 버전으로 재암호화하는 별도 마이그레이션으로 진행한다.
- 기기 키는 다른 기기로 복사하지 않는다. 서버 기록은 인증 세션과 공동 공간 접근이 복구되어야 재조회할 수 있다. 익명 인증의 재설치·기기 변경 복구 기능이 구현됐다는 뜻은 아니다.
- 이미 만들어진 서버 백업/PITR·기기 백업·과거 WAL·로그·사용자의 사진첩 복사본까지 이 변경으로 소급 삭제되지는 않는다. 로컬 `secure_delete`는 활성화했지만 플래시·WAL의 과거 물리 사본 완전 삭제를 보장하지 않는다.
- 카드/캡처 원문을 로그·오류 메시지·테스트 산출물에 기록하지 않는다. 개인 원본을 포함한 검증 파일은 사용 후 정리한다.

## 검증 범위

- Android·iOS 빌드와 모듈 규칙 검사.
- Android 실제 Keystore 암호화 왕복·무작위 IV·변조/문맥 불일치 거부·키 재조회, 실제 SQLite 기존 값 마이그레이션과 재실행 안전성.
- iPhone 시뮬레이터에서 기존 카드·지출 식별자/개수 보존, 민감 열 변환, 화면 표시 확인.
- 임시 PostgreSQL의 실제 pgcrypto로 기존 값 변환·재시도·조회·추가·수정·태그·삭제·문맥/암호문 변조 거부·권한 검증. 임시 검증에서는 Vault의 비밀 보관소를 대체했으므로 실제 Supabase Vault 동작을 검증했다고 표시하지 않는다.

참고: [Supabase Vault](https://supabase.com/docs/guides/database/vault), [PostgreSQL pgcrypto](https://www.postgresql.org/docs/current/pgcrypto.html), [ML Kit 기기 내 처리 정책](https://developers.google.com/ml-kit/terms).
