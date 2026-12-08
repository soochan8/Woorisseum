# 공동 지출·카드 서버 연결

## 구현 상태

- 서버 SQL: 테이블·RLS·조회/쓰기 RPC·가져오기·삭제 이력·Realtime publication 작성.
- SQL 검증: 2026-12-05, 별도 임시 PostgreSQL 17에서 12개 항목 통과.
- 원격 적용: 사용자가 schema·RPC·Realtime 세 파일 적용을 완료했다고 확인함.
- 앱 연결: `FinanceScope`로 개인 원본과 공동 캐시 구분, 카드·지출 Repository를 Koin에 연결.
- 카드: 공동 등록·조회·수정·삭제, 소유자·종류·revision 연결. 개인 카드는 로컬 유지.
- 지출: 공동 등록·조회·수정, 서버가 카드 소유자를 지출자로 확정. 개인 원본은 로컬 유지.
- 캐시: Room v9에서 인증 사용자·공간별 캐시 분리. 화면에는 기기 전용/공동 표시.
- 미확정 저장: 전송 전 명령 영속 보관, 동일 요청 재확인. 성공 영수증으로 캐시와 명령 삭제를 원자적으로 확정.
- 실시간 갱신: 앱 전경에서 현재 공간의 금융 구독 하나를 유지하고 목록·상세·카드 선택지의 DB 관찰에 반영.
- 복구: 화면 복귀·재구독 완료 후 재조회, 읽기 실패 시 최대 30초 간격 재시도, 30초 주기 누락 확인.
- 현재 범위 제외: 기존 로컬 기록 직접 가져오기(사용자 결정). 서버의 기존 IMPORT 계약은 남기되 앱에서 호출하지 않는다.
- 지출 삭제: 스와이프로 버튼 노출 후 명시적 삭제. 개인은 revision 조건부 로컬 삭제, 공동은 서버 삭제 확인 후 캐시 제거. 이미 삭제된 항목은 성공으로 처리.
- 아직 미구현: 일반 오프라인 신규 쓰기 큐.
- 검증: Android 빌드·iOS 호스트 빌드·moduleRules 통과. 두 플랫폼 앱 시작 확인.
- 데이터 보존: SQLite v8→v9 업그레이드에서 카드·지출·메모·첨부자료·FK 검증. iPhone 실제 앱에서 기존 지출 2건·카드 1건 유지 확인.
- 실시간 논리 검증: 운영 동기화 함수에 임시 이벤트 소스를 주입해 범위 전환·이벤트 병합·조회 중 추가 이벤트·자동 재시도·재접속·취소·재시작 8개 항목 통과.
- 삭제 검증: Android 앱에서 검증용 개인 지출 등록→스와이프 삭제→DB 제거·월 합계 복귀 확인, 기존 지출 2건의 모든 필드 보존. 조건부 삭제 쿼리의 revision·개인/공동 경계 확인.
- 검증 한계: 위 검증은 실제 Supabase WebSocket 전달이나 두 기기의 금융 등록·수정·삭제 왕복 대조를 대신하지 않는다.

관련 원칙: [아키텍처](rules/architecture.md), [로컬 DB와 동기화 경계](rules/local-database.md),
[기존 함께 쓰기 계약](household-api-contract.md).

## Supabase 적용 순서

기존 household 마이그레이션이 적용된 프로젝트의 SQL Editor에서 **새 Query·Role=postgres**로 파일 전체를 순서대로 실행한다.
키·URL·사용자 ID를 파일에 넣지 않는다. 앞서 적용한 household/장보기 파일을 다시 실행하지 않는다.

| 순서 | 파일 | 마지막 결과 |
| --- | --- | --- |
| 1 | [finance schema](../supabase/migrations/20261204000100_shared_finance_schema.sql) | 3행: `rls_enabled=true`, `authenticated_can_write=false`, `anon_has_access=false` |
| 2 | [finance RPC](../supabase/migrations/20261204000200_shared_finance_rpc.sql) | 2행: `authenticated_can_execute=true`, `anon_can_execute=false` |
| 3 | [finance Realtime](../supabase/migrations/20261204000300_shared_finance_realtime.sql) | `supabase_realtime / public / finance_workspaces` 1행 |

각 파일은 트랜잭션 단위다. 오류가 나면 다음 파일을 실행하지 않고 오류 전문을 확인한다.
**현재 사용자가 세 파일을 모두 적용했다고 확인했으므로 다시 실행할 필요가 없다.** SQL Editor 수동 실행은 CLI migration history에 자동 기록되지 않는다.

## 데이터·권한 정책

- 두 명이 연결된 공간에서만 금융 RPC를 사용한다. 연결 전 개인 기록은 기존 Room에 보관한다. 연결 후에도 개인 원본은 화면에 남기고 현재 공간의 공동 캐시와 함께 조회·집계한다. 가져오기 전까지 기기별 과거 합계가 다를 수 있다.
- 공간 구성원만 조회할 수 있으며 두 사람 모두 공동 지출·카드를 수정할 수 있다.
- 앱의 직접 INSERT/UPDATE/DELETE는 막고, 인증 세션을 확인하는 RPC만 쓰기를 수행한다.
- `auth.uid()`는 요청 실행자를 서버에서 확인하는 감사 정보다. 화면의 지출자는 별도 업무 값이다.
- 현금·계좌이체의 신규 지출자는 미지정 시 등록자이며, 지정 시 현재 구성원인지 확인한다.
- 카드 결제의 지출자는 카드 소유자다. 전달받은 이름·이모지를 신뢰하지 않고 서버 프로필로 확정한다.
- 기존 카드 ID를 유지한 지출 수정은 당시 카드명·카드사·지출자를 보존한다. 카드 변경·삭제가 과거 집계를 바꾸지 않는다.
- 다른 카드로 변경하면 현재 선택 가능한 카드·소유자를 다시 검증한다. 삭제 카드의 신규 선택은 차단한다.
- 카드 삭제는 카드만 삭제 표시하며 과거 지출은 남긴다. 지출 삭제도 삭제 표시로 전파한다.
- 예산·고정지출·카드 사진/링크·OCR·혜택 계산은 이 서버 범위에 포함하지 않는다.
- 새 테이블은 household FK를 가지므로 기존 `household_has_business_data`가 자료 있는 공간을 자동 보호한다.

## RPC 계약

### 목록 스냅샷

`get_shared_finance_page_v1(p_household_id, p_entity, p_after_id=null, p_expected_revision=null)`

- `p_entity`: `CARD` 또는 `EXPENSE`. ID 오름차순 최대 100건씩 삭제 표시 행까지 반환한다.
- 응답: `ok`, `household_id`, 문자열 `revision`, `rows`, `next_id`.
- 첫 페이지에서 받은 revision을 **카드·지출의 모든 후속 페이지**에 전달한다. `next_id=null`까지 조회한다.
- 중간 변경은 `STALE_SNAPSHOT`이다. 전체 조회를 제한 횟수만큼 다시 시도하고, 지속 실패 시 기존 캐시를 유지한다.
- 모든 페이지가 같은 revision일 때만 Room의 해당 공동 범위를 하나의 트랜잭션으로 갱신한다.
- 금액·revision은 JSON 문자열이다. Double로 변환하지 않고 Kotlin Long으로 파싱한다.
- 이벤트·오래된 저장 영수증을 최신 데이터로 병합하지 않는다. Realtime은 재조회 신호다.

### 변경

`mutate_shared_finance_v1(p_household_id, p_request_id, p_operation, p_input)`

| 작업 | 입력 |
| --- | --- |
| `ADD_CARD` | 새 UUID `id`, `alias`, `issuer`, 구성원 `owner_id`, `kind=CREDIT/DEBIT` |
| `UPDATE_CARD` | 같은 카드 필드 + 조회 당시 문자열 `expected_revision` |
| `DELETE_CARD` | `id`, `expected_revision` |
| `ADD_EXPENSE` | 새 UUID `id`, 문자열 `amount`, ISO 날짜 `date`, `merchant?`, `memo?`, `category`, `payment_type`, `card_id?`, `spender_id?` |
| `UPDATE_EXPENSE` | 같은 지출 필드 + `expected_revision` |
| `DELETE_EXPENSE` | `id`, `expected_revision` |
| `IMPORT` | 아래 명시적 가져오기 묶음 |

분류는 `FIXED/VARIABLE/IMPULSE`, 결제수단은 `CASH/BANK_TRANSFER/CARD`다.
카드 신규 선택 시 `spender_id`에 선택 당시 소유자 ID를 전달한다. 소유자가 바뀌었으면 `CONFLICT`를 반환한다.
각 필드의 값과 선택한 공간은 저장 요청을 시작할 때 확정한다.

성공: `ok=true`, `household_id`, 문자열 `revision`, `request_id`, `operation`, `data`.
같은 사용자·요청 ID·작업·입력의 재요청은 기존 성공 응답을 돌려주며 변경을 반복하지 않는다.
성공한 요청 ID에 다른 공간·작업·입력을 보내면 `REQUEST_ID_REUSED`다.
실패: `ok=false`, `error` 문자열. 미인증 호출은 SQL 권한 오류다.

주요 오류: `HOUSEHOLD_UNAVAILABLE`, `CONFLICT`, `NOT_FOUND`, `CARD_UNAVAILABLE`,
`INVALID_ARGUMENT`, `REQUEST_ID_REUSED`, `IMPORT_TOO_LARGE`, `STALE_SNAPSHOT`.
SDK 오류·위 코드는 data에서 domain 오류로 변환하고, 표시 문구는 feature에서 정한다.

### 명시적 가져오기 — 앱 개발 범위 제외

사용자 결정으로 가져오기 UI와 앱 호출은 추가하지 않는다. 아래는 이미 적용한 서버 SQL의 계약 기록이다.

- **자동 업로드하지 않는다.** 사용자가 고른 개인 카드·지출만 새 공유 ID로 복사한다. 원본은 보존한다.
- `IMPORT` 입력은 `cards`, `expenses` 배열이다. 한 묶음은 카드·지출 각각 최대 100건, JSON 2MiB다.
- 카드: `source_id`, `alias`, `issuer`, `owner?`, `kind?`, `archived?`.
- 지출: `source_id`, 일반 지출 값, 과거 `spender?`; 카드 결제는 `card_source_id`, 당시 `card={alias,issuer}`.
- 사람 스냅샷: `{user_id,name?,emoji?}`. 이모지는 프로필과 같은 대문자 코드다. 과거 미지정은 null로 보존한다.
- 삭제된 과거 카드가 필요하면 스냅샷으로 `archived=true` 카드를 함께 가져온다. 신규 선택에는 나오지 않는다.
- 서버는 `(공간,실행자,종류,원본ID)`를 매핑한다. 같은 원본을 다시 보내도 수정·재생성하지 않는다.
- 이미 가져온 기록을 공동 공간에서 삭제한 뒤 재가져와도 부활하지 않는다.
- 한 묶음은 모두 성공하거나 모두 롤백된다. 여러 묶음 사이에는 원자성이 없으므로 완료 묶음을 별도로 표시한다.
- 사진·링크는 전송 대상이 아니다. 가져온 카드의 서버 ID와 기기의 원본 ID를 혼동하지 않는다.

## 앱 연결 시 지켜야 할 경계

1. 개인 원본과 공동 캐시를 명시적으로 구분하고 조회·집계에서 중복하지 않는다.
2. 입력 시작 당시 공간을 고정한다. 저장 도중 연결이 바뀌면 다른 공간에 보내지 않는다.
3. 공유 쓰기는 우선 온라인 방식으로 연결한다. 네트워크 실패를 개인 저장 성공으로 바꾸지 않는다.
4. 전송 전 요청 ID·정확한 입력·인증 사용자·공간을 영속 보관한다. 응답 유실/재실행에는 같은 명령만 재전송한다.
5. 결과 미확정인 저장을 새로운 요청 ID로 반복하지 않는다. 성공 영수증과 캐시 갱신 실패를 구분한다.
6. 캐시된 공동 카드와 개인 카드의 ID를 구분한다. 과거 지출·카드 첨부자료를 지우거나 자동 공유하지 않는다.
7. 서버 연결 구현과 실제 두 기기 통합 검증·실시간 갱신 완료를 구분한다.

## 검증 범위

실제 서버와 분리한 PostgreSQL 17에서 최종 1회 실행하여 12개 검증 항목을 통과했다.
새 스키마 적용, 두 사용자 동시 수정, RLS/타 공간 차단,
직접 쓰기·anon RPC 차단, 동일 요청 재전송, 카드 소유자 집계, 과거 스냅샷 보존,
Long 금액, 잘못된 입력, 가져오기 롤백·중복·삭제 후 부활 방지, 100건 초과 페이지 조회를 확인한다.
이 검증은 실제 Supabase 적용·Realtime 전달·Android/iPhone UI 통합 검증을 대신하지 않는다.

## 금융 실시간 갱신 수명

- `shared`의 `FinanceSyncRoute`가 앱 전경/배경을 ViewModel에 전달한다. 구독 구현은 data에 남긴다.
- ViewModel은 이전 구독의 취소·정리를 기다린 뒤 재시작한다. 배경에서는 채널·조회·재시도 작업을 취소한다.
- `finance_workspaces`의 변경은 재조회 신호다. 금액이나 부분 행을 이벤트에서 가져와 합산하지 않는다.
- 초기 조회와 구독 완료 후 재조회를 모두 수행해 구독 사이의 누락을 복구한다.
- 변경 신호는 conflated channel에 합치며, 조회 중 도착한 신호는 다음 조회로 처리한다.
- 네트워크 오류는 기존 DB 캐시를 지우지 않고 화면에 안내한다. 재접속/주기 확인으로 재조회한다.
- 현재 사용자·공간이 달라지면 이전 채널을 취소하고 현재 범위의 캐시만 관찰한다.
- 편집 폼은 원본 revision과 초안을 유지한다. 실시간 변경으로 초안을 교체하지 않으며 저장 시 서버 충돌 검사를 사용한다.
- 이미 적용한 3차 Realtime SQL을 사용하며 이번 앱 변경에 추가 서버 SQL은 필요하지 않다.

## 지출 목록 삭제

- 목록에 표시한 revision을 Intent로 전달하고 현재 버전과 다르면 삭제 대신 충돌을 안내한다.
- 개인 삭제는 Room 트랜잭션과 조건부 DELETE를 사용하며 공동 캐시를 개인 삭제 쿼리로 지우지 않는다.
- 공동 삭제는 기존 `DELETE_EXPENSE` RPC를 사용한다. 서버 삭제 표시와 버전 변경은 상대방의 실시간 재조회를 유발한다.
- 서버 확인 전에는 목록에서 임의로 제거하지 않는다. 응답 유실 시 원래 요청 ID·범위·버전으로 재확인한다.
- 인증 확인 실패를 ‘지출 없음’으로 처리하지 않는다. 서버에서 이미 삭제됐다고 확인한 경우만 성공으로 정리한다.
- 카드 등록 정보·첨부자료는 삭제하지 않는다. 목록·합계·소비 비교·예산 집계는 DB 변경을 관찰해 갱신한다.
- 삭제 실행 취소·자동 삭제·추가 SQL·DB 스키마 변경은 포함하지 않는다.

## 지출 태그 확장

태그·모아보기·카드 선택 개선과 카드사별 사용액은 [지출 태그 문서](expense-tags.md)를 따른다.
공동 태그 저장에는 해당 문서의 20261207000100 SQL을 한 번 추가 적용해야 한다.
