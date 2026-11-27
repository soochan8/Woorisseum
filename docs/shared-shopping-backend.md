# 공용 장보기 서버 구성과 적용 절차

## 현재 단계

2026-11-27 기준, 공용 장보기 1차 서버 스키마와 2차 RPC의 적용 안내다. 기존 함께 쓰기 1~3차 위에 추가한다.

- 준비·로컬 검증 완료: 테이블, 제약, 서버 버전·시각, 조회 RLS, 읽기 전용 배포 점검 SQL.
- **1차 스키마의 원격 Supabase 적용 성공을 사용자에게 확인받았다.** 2차 RPC도 사용자에게 원격 적용 성공을 확인받았다. 상세 호출·배포 계약은 [공용 장보기 RPC 계약](shared-shopping-api-contract.md)을 따른다.
- 아직 구현하지 않은 것: Room 공유 캐시·동기화·영속 outbox, Realtime 구독, 로컬 기록 가져오기, 서버 완료 기록, 편집자 표시.
- 앱의 직접 INSERT·UPDATE·DELETE·TRUNCATE는 차단한다. 쓰기는 2차 공개 RPC로만 제공한다. 서버 SQL 적용만으로 앱 데이터가 공유되지는 않는다.
- 기존 사용자·초대·공간·Room 기록은 변경하거나 자동 업로드하지 않는다. 새 공유 목록·기본 분류·예시 물품도 자동 생성하지 않는다.

## KMP 앱과 서버의 경계

```text
feature:shopping → core:domain의 ShoppingRepository
                         ↑
core:data: 원격 DTO ↔ Mapper ↔ 도메인 모델
           Supabase RPC / Room / 동기화 조정
                         ↑
shared: DI 조립, 앱의 현재 공유 공간 연결
```

기존 로컬 Repository를 제거하지 않는다. 다음 단계에서 필요한 도메인 계약을 먼저 확정하고 data의 공통 `commonMain` 구현에 SDK를 배치한다. 화면이나 ViewModel에서 직접 Supabase 테이블을 변경하지 않는다. Android·iOS가 같은 계약·충돌 정책을 사용한다. 서버 마이그레이션 단계와 별도로 기본 앱 연결을 추가했다. Kotlin domain/data/feature만 변경하고, 테스트 소스·의존성·Room 스키마·버전은 변경하지 않았다. 앱의 구체적인 조회·저장·실패 복구 흐름은 [RPC 계약의 앱 기본 연결](shared-shopping-api-contract.md#앱-기본-연결)을 따른다.

## 테이블과 무결성

| 테이블 | 책임 |
| --- | --- |
| `public.shopping_lists` | 공간당 현재 목록 하나, 기본 분류 초기화 여부, 목록 revision과 후속 RPC의 잠금 기준 |
| `public.shopping_categories` | 이름·순서·이름 비교 키·삭제 표시 |
| `public.shopping_items` | 이름·자유 입력 수량·메모·선택 분류·구매 여부·삭제 표시 |

- 목록은 `household_id`가 기본키다. 물품·분류는 `(household_id, id)` 복합 기본키를 사용하고 ID는 UUID다. 모든 업무 테이블은 `households`를 직접 참조하므로 기존 초대 수락의 `household_has_business_data` 보호에 포함된다. 빈 목록 초기화 행도 서버 데이터로 취급해 준비 공간을 자동 폐쇄하지 않는다.
- 물품→분류 FK도 `(household_id, category_id)`로 묶는다. 다른 공간의 분류 UUID를 알아도 참조할 수 없다. 미분류는 null이며 별도 분류 행을 만들지 않는다.
- 현재 물품은 구매 여부와 무관하게 공간 안에서 이름이 정확히 같으면 중복이다. 대소문자·내부 공백은 구분한다. 이름의 비교는 `C` collation으로 명시한다.
- 현재 분류는 서버가 계산한 `lower(name)` 키로 중복을 검사한다. 이 키를 클라이언트에서 신뢰해 받지 않는다. PostgreSQL의 문자 변환 규칙이 서버의 최종 판단이다. Kotlin `lowercase()`와 일부 Unicode 문자의 변환이 다를 수 있으므로 후속 앱 검증은 서버 오류를 처리해야 하며 자동 이름 병합을 하지 않는다.
- 앞뒤 공백이 있는 값과 빈 문자열은 저장하지 않는다. 수량·메모의 빈 입력은 후속 RPC에서 null로 정규화한다. trim의 Unicode 집합은 SQL 함수에 명시한다. 1차 테이블에는 최대 글자 수를 소급 추가하지 않는다. 사용자가 승인한 2차 RPC 정책은 물품명·분류명·수량·메모 모두 Unicode 코드포인트 기준 최대 100자이며 전체·미분류 분류명은 예약한다. 앱 입력 검증은 다음 연결 단계에서 동일하게 맞춘다.
- 분류 순서는 `(position, id)`, 물품 순서는 `(created_at, id)`다. 위치 동률도 정렬 결과가 안정적이다. 순서 이동은 후속 RPC에서 이동 대상·기준 ID를 받으며 오래된 전체 배열로 덮어쓰지 않는다.
- 기존 로컬 기본 분류는 `produce` 등의 문자열 ID다. 서버 UUID와 동일하다고 가정하지 않는다. 사용자 동의에 따른 가져오기에서 ID 대응을 만들고, 로컬 ID를 서버 UUID 열에 그대로 넣지 않는다.

## 서버 버전과 동시성

| 값 | 변경 의미 |
| --- | --- |
| 목록 `revision` | 목록 행 갱신 시 증가. 후속 RPC가 실제 목록 변경마다 목록 행도 갱신해야 함 |
| 분류 `content_revision` | 이름 변경 시 증가. 순서 이동과 분리 |
| 물품 `content_revision` | 이름·수량·메모·분류 변경 시 증가 |
| 물품 `purchase_revision` | 구매 여부 변경 시 증가 |
| 분류·물품 `revision` | 해당 행 갱신 시 증가. 삭제 표시·순서 변경도 포함 |

트리거가 새 행의 버전을 1로 설정하고, 수정 시 이전 값에서 증가시킨다. 클라이언트가 제출한 버전·시각을 채택하지 않는다. 생성자·ID·공간·생성 시각은 바꿀 수 없다. 수정자는 `auth.uid()`가 있으면 해당 사용자로 기록하며, 관리 작업은 명시한 수정자를 사용한다. 외부 사용자의 요청에서 수정자 ID를 신뢰하지 않는 책임은 후속 RPC에 있다.

**버전 열·트리거만으로 충돌 처리가 완성된 것은 아니다.** 2차 RPC는 아래 잠금·검사·원자성 규칙을 구현하며, 향후 추가 RPC도 이를 따라야 한다.

1. 호출자의 `auth.uid()`·현재 구성원·열린 공유 공간을 검증한다. 요청의 사용자 ID를 신뢰하지 않는다.
2. 기존 초대 함수와 같은 순서로 사용자 advisory lock → 공간 UUID 오름차순 → 목록 행 → 필요한 업무 행을 잠근다. 업무 행을 먼저 잠근 뒤 부모 행을 요청하지 않는다.
3. 내용 수정은 `content_revision`, 구매 상태 변경은 `purchase_revision`을 비교한다. 기존 구매 체크 때문에 내용 초안이 불필요하게 충돌하지 않게 하고, 체크는 반전 대신 목표 상태를 받는다. 오래된 체크 재시도가 최신 해제를 덮어쓰지 않도록 한다.
4. `deleted_at is null` 및 예상 버전을 조건으로 갱신하고 행 수를 확인한다. 누락·삭제·충돌을 성공으로 숨기거나 자동 재생성하지 않는다.
5. 활성 분류만 선택할 수 있게 검증한다. FK는 다른 공간 참조를 막지만, soft-delete된 분류 참조까지 막지는 않는다. 분류 삭제와 물품 수정은 같은 목록 잠금 규칙을 사용한다.
6. 분류 삭제는 현재 물품의 미분류 이동과 분류 삭제 표시를 한 트랜잭션으로 처리한다. 앞으로 추가할 완료 기록의 분류명 스냅샷은 변경하지 않는다.
7. 초기 분류 생성은 최초 한 번만 하고 모두 삭제해도 재생성하지 않는다. 물품·분류 변경과 목록 revision 증가도 같은 트랜잭션에서 처리한다.
8. 재시도 가능한 쓰기는 안정적인 작업 ID와 결과 재조회·중복 방지 계약을 정한다. HTTP 타임아웃·코루틴 취소가 서버 롤백을 뜻한다고 가정하지 않는다. 예외를 삼켜 부분 커밋하지 않는다.

서버와 Room의 revision은 서로 다른 값이다. 서버의 bigint는 KMP의 Long으로 처리하며 부동소수점으로 변환하지 않는다. `updated_at`은 표시·감사용이고 누락 없는 변경 커서가 아니다.

## 삭제·RLS·실시간 반영

- 물품·분류 삭제는 `deleted_at`을 서버 시각으로 채우는 soft delete다. 일반 조회는 후속 API에서 활성 행만 반환하고, 동기화는 같은 구성원에게 보이는 삭제 표시를 사용한다.
- 삭제한 행의 복원·후속 수정·직접 DELETE는 막는다. 같은 이름을 다시 추가할 때에는 새 ID를 만든다. tombstone 정리 정책 없이 삭제 표시를 물리적으로 지우지 않는다.
- `authenticated`만 SELECT를 허용하고, 현재 열린 공간의 구성원만 그 공간의 행을 읽는다. 삭제 표시 행에도 동일한 RLS를 적용한다. 미연결 사용자와 JWT 없는 호출에는 행이 보이지 않고, `anon` 역할에는 테이블 접근 권한 자체를 주지 않는다.
- Supabase의 익명 로그인도 세션을 받은 뒤에는 `authenticated` 역할이다. 로그인 화면이 없다는 이유로 `anon`에 업무 접근을 열지 않는다.
- 직접 쓰기 정책·권한은 추가하지 않는다. 2차 `security definer` RPC는 RLS 자동 보호를 가정하지 않고 구성원·대상 공간·버전을 직접 검증하고, 앱 역할에는 해당 공개 RPC 실행만 허용한다.
- [3차 SQL](../supabase/migrations/20261127000300_shared_shopping_realtime.sql)은 `shopping_lists`만 `supabase_realtime` publication에 등록한다. 모든 실제 쓰기가 올리는 목록 revision을 재조회 신호로 사용하므로 물품·분류·삭제 payload를 별도로 병합하지 않는다. 구독 직후·재연결·화면 복귀 시 일관된 목록 스냅샷을 다시 읽어 누락을 복구한다. Realtime 이벤트 도착 순서나 기기 시각에만 의존하지 않는다.
- 편집자 표시·Presence는 저장 데이터의 편집 잠금이나 충돌 방지 장치가 아니다. [별도 private Presence 채널](shared-shopping-presence.md)로 처리한다.

공식 근거: [Supabase RLS와 역할](https://supabase.com/docs/guides/database/postgres/row-level-security), [Postgres Changes의 DELETE·RLS 제약](https://supabase.com/docs/guides/realtime/postgres-changes).

## Supabase에 적용하기

실제 KMP 앱에서도 서버 변경은 앱 빌드와 분리해 버전이 있는 마이그레이션으로 관리한다. Table Editor로 수동 생성해 저장소와 다른 구조를 만들지 않는다.

1. 앞선 household 1~3차가 적용된 **같은 Supabase 프로젝트**를 연다.
2. **SQL Editor → New query**, 실행 Role이 **postgres**인지 확인한다.
3. [20261127000100_shared_shopping_schema.sql](../supabase/migrations/20261127000100_shared_shopping_schema.sql) 전체를 복사해 한 번 실행한다. 키·URL·사용자 ID를 넣지 않는다. 기존 1~3차를 다시 실행하지 않는다.
4. 마지막 결과가 아래 표와 같은지 확인한다. 테이블 이름 순서와 무관하게 세 행이 모두 있어야 한다.
5. 추가로 [shared_shopping_schema.sql](../supabase/verification/shared_shopping_schema.sql)을 새 Query에서 실행하면 정책·복합 FK·여섯 트리거·내부 함수 권한을 읽기 전용으로 확인할 수 있다. 여러 결과 중 마지막은 함수 실행 권한 점검이다.

| table_name | rls_enabled | authenticated_can_read | authenticated_can_write | anon_has_access |
| --- | --- | --- | --- | --- |
| shopping_categories | true | true | false | false |
| shopping_items | true | true | false | false |
| shopping_lists | true | true | false | false |

테이블에 데이터가 없는 것은 정상이다. 회원별 초기화·샘플 데이터를 이번 마이그레이션에서 넣지 않는다. 경고창이 나오면 새 테이블·권한·트리거를 만드는 이 파일이 맞는지 확인하고 실행한다. 오류가 나면 뒤쪽 SQL만 임의로 재실행하거나 기존 테이블을 삭제하지 말고 전체 오류 메시지로 원인을 확인한다. 중간 오류는 명시한 트랜잭션에서 롤백되며, 성공 후 같은 마이그레이션을 다시 실행하면 기존 객체 충돌로 중단된다.

SQL Editor 실행은 CLI migration history를 자동 등록하지 않는다. 나중에 CLI 기반 배포를 도입하면 실제 적용 스키마와 버전을 비교하고 `migration repair` 등으로 적용 이력을 정합화한 뒤 이어서 배포한다. 이미 적용한 마이그레이션은 덮어쓰지 않고 후속 파일로 수정한다. 앱에는 publishable key만 두고 DB 비밀번호·service role key·관리 API 토큰을 넣지 않는다.

## 수행한 검증과 한계

폐기 가능한 로컬 PostgreSQL 17.12에서 앞선 세 마이그레이션부터 적용했다. 실제 RLS 역할로 두 구성원의 동일 조회, 다른 공간·미연결·JWT 없는 사용자·anon 차단, 직접 쓰기 차단을 확인했다. 공간을 넘는 분류 FK와 중복 제약, 구매·내용 버전 분리, 동일 버전 조건의 동시 갱신에서 한 요청만 반영되는 것, 카테고리 미분류 이동·삭제 표시의 커밋/롤백, 이름 재사용·삭제 행 수정 차단, 기존 초대의 서버 데이터 보존 검사와 읽기 전용 배포 점검을 확인했다.

로컬 검증은 Supabase Auth·Realtime 서비스 전체를 실행한 검증이 아니다. 원격에서 실제 두 JWT를 사용한 RLS·RPC·동기화 검증은 후속 쓰기 API·앱 연결 단계에서 수행한다. 이 문단은 1차 SQL 검증 범위다. 이후 기본 앱 연결의 Android·iOS 빌드·실행 검증은 RPC 계약의 앱 실행 검증 범위를 참고한다.
