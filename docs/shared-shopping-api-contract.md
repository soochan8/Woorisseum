# 공용 장보기 RPC 계약

## 상태와 범위

2026-11-27 기준 공용 장보기 2차다. 사용자가 1차 스키마의 원격 적용 성공을 확인했다. 2차 RPC도 사용자에게 원격 적용 성공을 확인받았다. 앱의 기본 저장소와 실시간 구독을 연결한다. 3차 SQL은 `shopping_lists`만 Realtime publication에 등록하며 사용자가 원격 적용을 확인했다. Room 공유 캐시는 후속 단계다.

[2차 마이그레이션](../supabase/migrations/20261127000200_shared_shopping_rpc.sql)은 목록 조회, 최초 분류 초기화, 물품·카테고리 관리 API만 추가한다. 앱·Room·Realtime publication·과거 완료 기록은 변경하지 않는다. 로컬 기록을 자동 업로드하거나 기존 공간에 예시 데이터를 넣지 않는다.

## 호출·권한

- 공개 함수는 Supabase PostgREST의 `/rest/v1/rpc/<함수명>`을 통해 호출한다. KMP에서는 data/commonMain의 Supabase 데이터 소스가 담당한다. DTO·SDK·전송 오류는 data 내부에서 변환한다.
- 모든 함수는 사용자 세션 JWT가 필요하다. Publishable key만으로는 사용할 수 없다. 익명 로그인도 인증 후에는 `authenticated` 역할이다.
- `p_household_id`는 호출자의 현재 열린 공유 공간이어야 한다. 존재하지 않는 공간·다른 공간·미연결 사용자에는 같은 `HOUSEHOLD_UNAVAILABLE`을 반환하고 다른 공간의 존재를 노출하지 않는다.
- 이 API는 현재 공간의 구성원 권한을 기준으로 한다. 아직 1인 준비 공간인 구성원도 자기 공간에 접근할 수 있지만, 미연결 상태에서 앱이 쓰는 로컬 목록을 이 API로 자동 옮기지 않는다. 서버 데이터가 생긴 준비 공간은 기존 초대 API가 자동 이동·폐쇄하지 않는다.
- 공개 함수만 `security definer`이며 `search_path=''`을 고정한다. 내부 함수·영수증 테이블은 앱에서 호출·조회할 수 없다. 앱의 직접 테이블 쓰기 권한은 여전히 없다.
- 조회는 현재 구성원과 공간·목록·분류·물품을 STABLE 함수의 단일 SELECT 스냅샷으로 읽는다. 쓰기는 사용자 advisory lock → 공간 → 목록 → 업무 행 순서로 잠근 뒤 권한을 재확인한다. 서로 다른 공간의 업무 잠금을 공유하지 않는다.

공식 근거: [Supabase Database Functions의 권한·search_path](https://supabase.com/docs/guides/database/functions), [PostgreSQL 함수의 스냅샷 가시성](https://www.postgresql.org/docs/17/spi-visibility.html).

## 공통 응답·입력

```json
{"ok":true,"data":{},"error":null}
{"ok":false,"data":null,"error":{"code":"VERSION_CONFLICT","field":"content_revision","details":null}}
```

HTTP 200도 업무 실패일 수 있다. JWT 없음·전송 파라미터 타입 오류·서버의 예상하지 못한 SQL 오류는 이 업무 envelope와 별도로 처리한다. 예상하지 못한 오류를 정상 실패로 바꾸어 부분 커밋하지 않는다.

사용자 승인 입력 정책:

| 값 | 정책 |
| --- | --- |
| 물품명·카테고리명 | 서버 trim 후 1~100 Unicode 코드포인트 |
| 수량·단위 | 선택 자유 입력, trim 후 최대 100 코드포인트, 비면 null |
| 메모 | 선택 입력, trim 후 최대 **100** 코드포인트, 비면 null |
| 분류 | 선택 UUID, 미분류는 null. 현재 공간의 활성 분류만 허용 |
| 카테고리 예약 이름 | 현재 UI의 `전체`, `미분류`를 이름으로 등록 불가 |

입력 제한은 새 RPC에서 검증한다. 이미 적용한 1차 스키마를 수정하거나 기존 데이터를 자르지 않는다. 다음 앱 연결 단계에서 공통 입력 검증과 오류 표시를 같은 정책으로 맞춘다. 물품 이름은 정확히 같을 때, 분류 이름은 서버 `lower(name)` 키가 같을 때 중복이다. 구매 완료인 물품도 활성 목록의 중복 검사에 포함한다.

## 조회

`get_shared_shopping_list_v1(p_household_id uuid)`

`data`는 다음 필드다.

| 필드 | 의미 |
| --- | --- |
| `household_id` | 조회 공간 |
| `revision` | 목록 버전. 목록 자체가 없으면 가상의 0 |
| `categories_initialized` | 최초 기본 분류 생성 여부 |
| `categories` | 활성 분류 배열. position, id 순서 |
| `items` | 활성 물품 배열. created_at, id 순서 |

조회는 목록을 생성하지 않는다. 없는 목록은 빈 배열·initialized=false를 반환한다. 삭제 행은 포함하지 않는다. 다음 동기화 단계에서 이 완전한 스냅샷을 현재 공간의 서버 캐시에 반영해 삭제도 복구한다. 사용자 개인 로컬 기록까지 통째로 지우는 의미가 아니다. `updated_at`을 변경 커서로 사용하지 않는다.

물품 JSON은 1차 테이블의 열 이름을 사용하며 `id`, `household_id`, `name`, `quantity`, `memo`, `purchased`, `category_id`, `content_revision`, `purchase_revision`, `revision`, 생성·수정 사용자와 시각, `deleted_at`을 포함한다. 분류도 테이블 열 이름을 사용하되 내부 비교 키 `name_key`는 노출하지 않는다. bigint는 KMP Long으로 처리한다.

## 쓰기 함수

모든 쓰기는 공통으로 `p_household_id uuid`, `p_request_id uuid`를 받고 아래 인자를 추가로 받는다. null 가능한 인자도 명시해서 보낸다. 오버로드나 기본 인자는 없다.

| 함수 | 추가 인자 |
| --- | --- |
| `initialize_shared_shopping_v1` | `p_category_names text[]` |
| `add_shared_shopping_item_v1` | `p_item_id uuid`, `p_name text`, `p_quantity text`, `p_memo text`, `p_category_id uuid` |
| `update_shared_shopping_item_v1` | 위 물품 인자 + `p_expected_content_revision bigint` |
| `set_shared_shopping_purchased_v1` | `p_item_id uuid`, `p_purchased boolean`, `p_expected_purchase_revision bigint` |
| `delete_shared_shopping_item_v1` | `p_item_id uuid`, `p_expected_revision bigint` |
| `add_shared_shopping_category_v1` | `p_category_id uuid`, `p_name text` |
| `rename_shared_shopping_category_v1` | `p_category_id uuid`, `p_name text`, `p_expected_content_revision bigint` |
| `delete_shared_shopping_category_v1` | `p_category_id uuid`, `p_expected_content_revision bigint`, `p_expected_item_count bigint` |
| `move_shared_shopping_category_v1` | `p_category_id uuid`, `p_before_category_id uuid` |

- 초기화는 기본 분류의 이름 배열을 받아 서버 UUID를 생성한다. 요청당 0~100개 이름을 허용한다. 처음 성공한 초기화만 적용하며, 이후 다른 기본 이름을 보내거나 분류를 모두 삭제해도 자동 재생성하지 않는다. 기존 미초기화 목록에 데이터가 있으면 덮어쓰지 않고 `INITIALIZATION_CONFLICT`다. 물품·분류 쓰기는 초기화 이후에만 가능하다.
- 신규 물품·분류의 UUID는 앱이 명령 생성 시 한 번 정하고 재시도 때 유지한다. 같은 이름으로 새 항목을 만들 때에는 새 UUID를 쓴다. 이미 사용한 UUID는 삭제 후에도 재사용하지 않는다.
- 내용 수정은 이름·수량·메모·분류만 변경한다. 구매 체크를 보존하며 `content_revision`만 비교한다.
- 구매 체크는 반전이 아닌 목표 boolean을 받고 `purchase_revision`을 비교한다. 내용 수정이 동시에 일어나도 체크 버전과 분리된다.
- 물품 삭제는 화면에서 본 **행 전체 `revision`**을 비교한다. 그동안 수정·체크된 항목을 조용히 지우지 않는다. 이미 없거나 삭제된 항목은 changed=false 성공이다.
- 분류 이름 변경은 `content_revision`을 비교한다. 순서 이동만으로 이름 초안이 충돌하지 않는다.
- 분류 삭제는 이름 버전과 사용자가 안내받은 현재 물품 수를 검사한다. 수가 달라지면 `CATEGORY_USAGE_CHANGED`와 `details.current_item_count`를 반환하므로 앱은 최신 내용으로 삭제를 다시 확인한다. 성공 시 현재 물품의 미분류 이동·분류 삭제 표시·남은 분류 순서 정리·목록 버전을 한 트랜잭션으로 확정한다. 이미 삭제된 분류는 changed=false다.
- 순서 이동은 최신 배열에서 이동 의도를 적용한다. before=null은 맨 뒤, 자신 앞으로 이동은 changed=false다. 이동·기준 분류가 사라졌으면 오류이며 오래된 전체 배열을 복원하지 않는다.
- 삭제는 tombstone만 남기고 복원하지 않는다. 삭제한 물품·분류를 내용 수정으로 재생성하지 않는다.

### 성공 영수증

`data`의 공통 필드는 `household_id`, `request_id`, `operation`, `changed`, `list_revision`이다. 물품 추가·수정·체크는 `item`, 분류 추가·이름 변경은 `category`를 더 반환한다. 삭제·순서 이동은 `id`, 분류 삭제는 `affected_item_count`도 반환한다. 초기화의 생성된 분류 UUID·전체 순서는 목록 조회로 확인한다.

실제 변화가 있을 때만 목록 버전이 증가한다. 새 요청이어도 동일 내용 저장·동일 체크·같은 위치 이동·재초기화·이미 없는 항목 삭제는 버전을 올리지 않는다. 단, 유효한 새 요청의 버전 검사는 먼저 수행하므로 stale revision을 제출하면 동일 값이어도 충돌할 수 있다.

## 재시도·중복 방지

- `(user_id, request_id)`로 **성공한 명령과 원본 입력**을 private 영수증 테이블에 보관한다. 목록 변경·목록 버전·영수증은 한 트랜잭션이다. 같은 사용자의 두 기기가 같은 요청을 동시에 보내도 한 번만 적용한다.
- 같은 ID·공간·함수·입력이면 저장된 영수증을 반환한다. 일부 인자만 바꾸거나 다른 작업에 성공했던 ID를 재사용하면 `REQUEST_ID_REUSED`다. 입력 비교는 원본 JSON이므로 trim 결과가 같더라도 공백을 바꾸면 다른 입력이다. outbox에는 재전송할 인자를 그대로 보관한다.
- 실패한 업무 명령은 영수증을 저장하지 않는다. 업무 실패는 자동 재시도하지 말고 최신 상태를 확인하고 새 사용자 동작에 새 ID를 쓴다. 네트워크 타임아웃은 같은 ID·같은 인자로 재시도한다.
- 재생된 영수증은 **당시의 결과**다. 그 이후 수정·삭제된 데이터보다 오래될 수 있으므로 영수증의 item을 무조건 캐시에 덮어쓰지 않는다. 명령 확인 후 최신 목록을 다시 읽고 현재 버전을 후퇴시키지 않는다.
- 예: 구매 true 명령 성공 → 상대가 false로 변경 → 첫 명령 재전송이면, 이전 성공 영수증만 반환하고 현재 false는 유지한다.
- 성공 당시의 공간이 현재 공간과 다르면 영수증도 반환하지 않는다. 오래된 큐를 새 공간에 자동 적용하지 않는다.
- 영수증은 아직 자동 정리하지 않는다. 보존 기한·outbox 만료 계약 없이 정리하면 오래된 재시도가 재적용될 수 있다. 앱에서는 영수증 테이블에 접근하지 않고 RPC만 사용한다.

## 업무 오류

| code | 처리 방향 |
| --- | --- |
| `HOUSEHOLD_UNAVAILABLE` | 현재 공유 상태 재조회. 다른 공간으로 자동 재전송하지 않음 |
| `INVALID_ARGUMENT` | field에 해당하는 입력 수정 |
| `LIST_NOT_INITIALIZED` | 초기화 상태 확인 후 최초 초기화 |
| `INITIALIZATION_CONFLICT` | 기존 서버 데이터 보존. 임의 삭제·재초기화 금지 |
| `DUPLICATE_NAME` | 기존 목록 확인. 자동 병합하지 않음 |
| `RESERVED_NAME` | 전체·미분류 외의 분류 이름 입력 |
| `ID_ALREADY_EXISTS` | 삭제 행 포함 ID 재사용 금지. 새 사용자 추가에 새 UUID 사용 |
| `ITEM_NOT_FOUND` / `CATEGORY_NOT_FOUND` | 최신 목록 반영. 삭제 항목 자동 재생성 금지 |
| `VERSION_CONFLICT` | 최신 값과 초안 비교 후 사용자 재시도 |
| `CATEGORY_USAGE_CHANGED` | 최신 사용 물품 수를 안내하고 삭제 재확인 |
| `REQUEST_ID_REUSED` | 요청 ID·원본 인자 저장 로직 점검. 자동으로 새 ID를 만들어 쓰지 않음 |

## 원격 적용·점검

1. 1차 장보기 스키마를 적용한 같은 프로젝트의 SQL Editor에서 **New query**, Role=**postgres**를 선택한다.
2. [20261127000200_shared_shopping_rpc.sql](../supabase/migrations/20261127000200_shared_shopping_rpc.sql) 전체를 한 번 실행한다. 기존 파일을 다시 실행하거나 키·URL·사용자 ID를 넣지 않는다.
3. 마지막 결과가 **공개 함수 10행, authenticated_can_execute=true / anon_can_execute=false**인지 확인한다.
4. [shared_shopping_rpc.sql](../supabase/verification/shared_shopping_rpc.sql)로 함수 설정·내부 접근 차단·직접 DML 차단을 추가 점검한다. 읽기 전용이며 실제 데이터를 넣거나 지우지 않는다.

## 검증과 한계

폐기 가능한 로컬 PostgreSQL 17.12에서 기존 마이그레이션부터 다섯 파일을 적용하고 실제 `authenticated`/`anon` 역할로 호출했다. 두 공간을 기존 초대 API로 구성해 접근 격리·동일 조회, 동시 초기화·동일 요청·중복 이름, 내용·구매 동시 수정, stale 버전과 늦은 재시도, 100 코드포인트·메모 제한, 순서 변경·예약 이름·분류 사용 수 확인을 검증했다. 분류 삭제 중 강제로 오류를 내어 물품 이동·삭제·목록 버전·영수증이 함께 롤백되는 것과, 미커밋 삭제 중 조회에는 이전 스냅샷 전체가 보이고 커밋 후에는 새 스냅샷 전체가 보이는 것을 확인했다.

실제 Supabase Auth JWT·PostgREST·모바일 네트워크·Realtime까지 수행한 통합 검증은 아니다. 원격 적용 후 KMP Repository·동기화 연결 단계에서 추가 검증한다. 앱·의존성이 바뀌지 않아 Android·iOS 앱 빌드는 실행하지 않았다.

## 앱 기본 연결

- feature는 `ShoppingRepository` 도메인 계약을 사용한다. `ShoppingScope.Personal`과 `ShoppingScope.Shared(householdId)`는 업무 범위이며 Room·Supabase 타입을 도메인에 넣지 않는다.
- data의 `DefaultShoppingRepository`가 연결 상태에 따라 `LocalShoppingRepository` 또는 `SupabaseShoppingDataSource`를 사용한다. 원격 DTO는 순수 Mapper에서 도메인 목록으로 변환하며 공간·ID·분류 참조·버전을 확인한다. DI는 data에 정의하고 shared에서 조립한다.
- 미연결 사용자의 기록은 기존 Room에 남는다. 연결 후 공동 목록을 조회하며 개인 항목을 자동 업로드하지 않는다. 범위가 바뀌면 이전 입력·선택 분류를 공동 목록에 자동 적용하지 않는다. 저장 요청은 화면에서 본 범위를 함께 전달하며 현재 범위와 다르면 차단한다.
- 첫 조회에서 연결 상태를 확인할 수 없으면 실패를 표시한다. 공유 조회 실패를 개인 목록으로 오인해 저장하지 않는다. 공동 목록은 온라인 상태에서 사용하며, 오프라인 공유 캐시·동기화 큐는 아직 없다.
- 구매 체크는 purchaseRevision, 내용은 revision(content_revision), 삭제는 rowRevision을 사용한다. 개인 목록의 purchaseRevision=0은 기존 로컬 스키마의 미추적 값이다. 서버의 양수 버전과 혼용하거나 서로 다른 범위의 버전을 비교하지 않는다.
- 쓰기마다 서버 영수증을 확인하고 최신 스냅샷을 조회한다. 성공 영수증의 오래된 item을 UI에 직접 적용하지 않는다. 저장 성공 후 목록 조회만 실패하면 저장 성공을 유지하고 목록을 다시 불러오도록 안내한다.
- 불확실한 쓰기는 현재 프로세스에서 같은 작업 ID·입력으로 유지한다. 확인 전 새 쓰기는 막고 ‘저장 결과 확인’에서 재전송한다. 이는 영속 outbox가 아니므로 프로세스 종료 후 자동 재전송하지 않는다. 재실행 때 최신 서버 목록을 읽는다.
- 활성 목록·카테고리 화면에서는 `shopping_lists`의 범위별 변경을 구독하고 일관된 전체 스냅샷을 다시 조회한다. 행 이벤트를 현재 UI에 직접 병합하지 않는다. 구독 직후에도 재조회하여 초기 조회와 구독 사이의 누락을 복구한다.
- 화면 비활성화 시 구독을 정리하고, 복귀 시 범위·목록을 다시 확인한다. 연결/읽기 실패는 활성 화면에서 최대 30초 간격으로 재시도한다. 쓰기 자동 재시도와는 구분하며, 불확실한 쓰기는 사용자의 명시적 재시도로 같은 요청 ID를 사용한다.
- 편집 중 초안과 원본 버전은 갱신으로 덮어쓰지 않는다. 서버 충돌 검사는 그대로 적용한다. 연결 상태는 화면 상태로 전달한다. 접속·편집 위치의 후속 구현은 [Presence 문서](shared-shopping-presence.md)를 따른다.
- 글자 수 제한은 도메인의 ShoppingText와 feature 입력 검증에서 같은 100 코드포인트 정책을 사용한다. 입력을 임의로 잘라 저장하지 않는다.

### 앱 실행 검증 범위

Android·iOS Simulator 프레임워크·서명된 Xcode 앱 빌드와 moduleRules를 통과했다. 기존 사용자와 분리한 임시 Android 사용자와 Supabase 사용자로 개인 Room 저장 → 초대 수락 → 공동 목록 전환 → 앱 추가가 상대 계정의 RPC 조회에 보이는 것을 확인했다. 개인 물품이 공동 목록에 자동 업로드되지 않았으며, 실제 앱의 구매 체크·메모 수정과 프로세스 재시작 후 서버 재조회도 확인했다. 임시 Android 사용자는 검증 뒤 정리했다.

앱에서 통신을 강제로 끊는 경우와 두 화면의 강제 수정 충돌까지 자동 재현한 검증은 완료하지 않았다. 해당 정책은 서버의 경합·재시도·롤백 검증과 앱 상태 전이 코드 검토로 확인했다. 이 기록은 기본 저장소 연결 단계의 검증 범위다. 실시간 연결 단계 검증은 별도로 아래 기록한다.


### 실시간 연결 실행 검증

2026-11-27 공통 코드의 Android 앱 빌드, iOS Simulator 프레임워크·서명된 Xcode 앱 빌드와 moduleRules를 통과했다. iPhone 시뮬레이터에서 정상 화면 실행을 확인했다. 두 사용자 동작은 기존 사용자와 분리한 임시 Android 앱 사용자와 상대 Supabase 계정의 RPC를 조합해 한 차례 검증했다.

- 실제 초대 수락 후 실시간 구독 상태가 표시되었다.
- 상대방의 물품 추가·구매 상태·카테고리 이름 변경이 수동 새로고침 없이 반영되었다.
- 앱 편집 중 상대방이 먼저 수정한 뒤 오래된 초안을 저장하면 충돌로 차단되고 상대방의 저장 내용이 보존되었다.
- 백그라운드에서 추가된 항목이 앱 복귀 후 조회되었다.
- 에뮬레이터의 Wi-Fi·모바일 데이터를 끈 동안 상대방이 추가한 항목이 네트워크 복구 후 자동으로 조회되었다.

임시 사용자 초기 네트워크 비활성화와 화면 밖 항목을 찾지 못한 자동 조작 문제는 환경·스크롤을 조정하여 확인했다. 위 기능 검증에서 앱 오류는 발견하지 못했다. iOS에서 두 기기 간 UI 자동 조작까지 검증한 것은 아니다. 디스크 outbox·오프라인 공유 캐시·편집자 Presence는 이번 범위가 아니다.


## 완료 기록 후속 계약

[장보기 마치기·완료 기록](shared-shopping-completion.md)에 5차 SQL, 원자적 완료, 기록 페이지 조회와 개인 Room v5 연결을 정리한다. 현재 목록 API에는 `completion_available`, `trip_count`를 추가하며 기존 필드는 유지한다.
