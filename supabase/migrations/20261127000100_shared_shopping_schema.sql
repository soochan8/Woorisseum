-- 공용 장보기 1차: 테이블·무결성·서버 버전·조회 RLS.
-- 앞선 household 1~3차 적용 후 SQL Editor의 Role=postgres에서 전체를 한 번 실행한다.
-- 키·URL·사용자 ID를 바꿔 넣지 않는다. 기존 사용자·기록·Room DB를 변경하지 않는다.
-- 이번 단계는 조회만 허용한다. 쓰기 RPC·앱 동기화·Realtime 구독은 다음 단계다.
-- SQL Editor 수동 실행은 CLI migration history에 자동 기록되지 않는다.

begin;

do $preflight$
begin
    if current_user <> 'postgres' then
        raise exception 'Run this migration as postgres in Supabase SQL Editor';
    end if;
    if current_setting('server_version_num')::integer < 150000
       or current_setting('server_encoding') <> 'UTF8' then
        raise exception 'PostgreSQL 15+ with UTF8 encoding is required';
    end if;
    if to_regprocedure('public.accept_household_invitation_v1(text)') is null
       or to_regprocedure('woorisseum_private.current_household_id()') is null
       or to_regprocedure('woorisseum_private.household_has_business_data(uuid)') is null then
        raise exception 'Apply all three household migrations first';
    end if;
end;
$preflight$;

-- 프로필과 동일한 Unicode White_Space 집합이다. 후속 RPC도 이 함수를 사용한다.
create function woorisseum_private.shopping_trim(p_value text)
returns text language sql immutable strict set search_path = ''
as $function$
    select btrim(p_value,
        U&'\0009\000A\000B\000C\000D\0020\0085\00A0\1680\2000\2001\2002\2003\2004\2005\2006\2007\2008\2009\200A\2028\2029\202F\205F\3000');
$function$;

-- 한 공유 공간에 현재 목록 하나. 아직 어떤 사용자에게도 목록을 자동 생성하지 않는다.
-- 이 행을 후속 RPC에서 먼저 잠가 기본 분류 초기화·이동·삭제·일괄 작업을 직렬화한다.
create table public.shopping_lists (
    household_id uuid primary key references public.households(id) on delete restrict,
    categories_initialized boolean not null default false,
    revision bigint not null default 1 check (revision >= 1),
    created_by uuid not null default auth.uid() references public.profiles(user_id) on delete restrict,
    updated_by uuid not null default auth.uid() references public.profiles(user_id) on delete restrict,
    created_at timestamptz not null default clock_timestamp(),
    updated_at timestamptz not null default clock_timestamp(),
    constraint shopping_lists_times_valid check (
        isfinite(created_at) and isfinite(updated_at) and updated_at >= created_at
    )
);

create table public.shopping_categories (
    household_id uuid not null references public.households(id) on delete restrict,
    id uuid not null default gen_random_uuid(),
    name text not null,
    -- 비교 키는 앱에서 신뢰해 받지 않고 서버가 계산한다.
    name_key text collate "C" generated always as (lower(name)) stored,
    position bigint not null check (position >= 0),
    content_revision bigint not null default 1 check (content_revision >= 1),
    revision bigint not null default 1 check (revision >= 1),
    created_by uuid not null default auth.uid() references public.profiles(user_id) on delete restrict,
    updated_by uuid not null default auth.uid() references public.profiles(user_id) on delete restrict,
    created_at timestamptz not null default clock_timestamp(),
    updated_at timestamptz not null default clock_timestamp(),
    deleted_at timestamptz,
    primary key (household_id, id),
    foreign key (household_id) references public.shopping_lists(household_id) on delete restrict,
    constraint shopping_categories_name_valid check (
        name <> '' and name = woorisseum_private.shopping_trim(name)
    ),
    constraint shopping_categories_times_valid check (
        isfinite(created_at) and isfinite(updated_at) and updated_at >= created_at
        and (deleted_at is null or (isfinite(deleted_at) and deleted_at = updated_at))
    )
);

-- 삭제한 이름은 다시 사용할 수 있다. 위치 동률은 id로 안정적으로 정렬한다.
create unique index shopping_categories_active_name_unique
    on public.shopping_categories (household_id, name_key) where deleted_at is null;
create index shopping_categories_active_order
    on public.shopping_categories (household_id, position, id) where deleted_at is null;

create table public.shopping_items (
    household_id uuid not null references public.households(id) on delete restrict,
    id uuid not null default gen_random_uuid(),
    name text collate "C" not null,
    quantity text,
    memo text,
    purchased boolean not null default false,
    category_id uuid,
    content_revision bigint not null default 1 check (content_revision >= 1),
    purchase_revision bigint not null default 1 check (purchase_revision >= 1),
    revision bigint not null default 1 check (revision >= 1),
    created_by uuid not null default auth.uid() references public.profiles(user_id) on delete restrict,
    updated_by uuid not null default auth.uid() references public.profiles(user_id) on delete restrict,
    created_at timestamptz not null default clock_timestamp(),
    updated_at timestamptz not null default clock_timestamp(),
    deleted_at timestamptz,
    primary key (household_id, id),
    foreign key (household_id) references public.shopping_lists(household_id) on delete restrict,
    -- 다른 공유 공간의 분류를 참조할 수 없다. 분류가 선택되지 않으면 null이다.
    foreign key (household_id, category_id) references public.shopping_categories(household_id, id) on delete restrict,
    constraint shopping_items_name_valid check (
        name <> '' and name = woorisseum_private.shopping_trim(name)
    ),
    constraint shopping_items_optional_text_valid check (
        (quantity is null or (quantity <> '' and quantity = woorisseum_private.shopping_trim(quantity)))
        and (memo is null or (memo <> '' and memo = woorisseum_private.shopping_trim(memo)))
    ),
    constraint shopping_items_times_valid check (
        isfinite(created_at) and isfinite(updated_at) and updated_at >= created_at
        and (deleted_at is null or (isfinite(deleted_at) and deleted_at = updated_at))
    )
);

-- 구매 완료도 현재 목록에 남아 있는 동안 중복 검사에 포함한다.
-- 대소문자·내부 공백은 유지한다. 자동 병합하지 않는다.
create unique index shopping_items_active_name_unique
    on public.shopping_items (household_id, name) where deleted_at is null;
create index shopping_items_active_order
    on public.shopping_items (household_id, created_at, id) where deleted_at is null;
create index shopping_items_category_reference
    on public.shopping_items (household_id, category_id) where category_id is not null;

-- 타임스탬프·버전은 서버에서만 결정한다. 이것만으로 CAS가 구현되는 것은 아니다.
-- 후속 쓰기 RPC가 expected_*_revision 검사 후 해당 필드만 변경해야 한다.
create function woorisseum_private.stamp_shopping_list()
returns trigger language plpgsql set search_path = ''
as $function$
begin
    if tg_op = 'INSERT' then
        new.revision := 1;
        new.created_at := clock_timestamp();
    else
        if new.household_id is distinct from old.household_id
           or new.created_by is distinct from old.created_by
           or new.created_at is distinct from old.created_at then
            raise exception 'Shopping list identity is immutable';
        end if;
        if old.categories_initialized and not new.categories_initialized then
            raise exception 'Shopping category initialization cannot be reset';
        end if;
        new.revision := old.revision + 1;
    end if;
    new.updated_at := greatest(clock_timestamp(), new.created_at,
        case when tg_op = 'UPDATE' then old.updated_at else new.created_at end);
    new.updated_by := coalesce(auth.uid(), new.updated_by);
    return new;
end;
$function$;

create function woorisseum_private.stamp_shopping_category()
returns trigger language plpgsql set search_path = ''
as $function$
begin
    if tg_op = 'INSERT' then
        if new.deleted_at is not null then raise exception 'Cannot insert a deleted category'; end if;
        new.revision := 1;
        new.content_revision := 1;
        new.created_at := clock_timestamp();
    else
        if old.deleted_at is not null then raise exception 'Deleted categories are immutable'; end if;
        if new.household_id is distinct from old.household_id or new.id is distinct from old.id
           or new.created_by is distinct from old.created_by or new.created_at is distinct from old.created_at then
            raise exception 'Shopping category identity is immutable';
        end if;
        new.revision := old.revision + 1;
        new.content_revision := old.content_revision + (case when new.name is distinct from old.name then 1 else 0 end);
    end if;
    new.updated_at := greatest(clock_timestamp(), new.created_at,
        case when tg_op = 'UPDATE' then old.updated_at else new.created_at end);
    new.updated_by := coalesce(auth.uid(), new.updated_by);
    if new.deleted_at is not null then new.deleted_at := new.updated_at; end if;
    return new;
end;
$function$;

create function woorisseum_private.stamp_shopping_item()
returns trigger language plpgsql set search_path = ''
as $function$
begin
    if tg_op = 'INSERT' then
        if new.deleted_at is not null then raise exception 'Cannot insert a deleted item'; end if;
        new.revision := 1;
        new.content_revision := 1;
        new.purchase_revision := 1;
        new.created_at := clock_timestamp();
    else
        if old.deleted_at is not null then raise exception 'Deleted items are immutable'; end if;
        if new.household_id is distinct from old.household_id or new.id is distinct from old.id
           or new.created_by is distinct from old.created_by or new.created_at is distinct from old.created_at then
            raise exception 'Shopping item identity is immutable';
        end if;
        new.revision := old.revision + 1;
        new.content_revision := old.content_revision + (case when
            row(new.name, new.quantity, new.memo, new.category_id) is distinct from row(old.name, old.quantity, old.memo, old.category_id)
            then 1 else 0 end);
        new.purchase_revision := old.purchase_revision + (case when new.purchased is distinct from old.purchased then 1 else 0 end);
    end if;
    new.updated_at := greatest(clock_timestamp(), new.created_at,
        case when tg_op = 'UPDATE' then old.updated_at else new.created_at end);
    new.updated_by := coalesce(auth.uid(), new.updated_by);
    if new.deleted_at is not null then new.deleted_at := new.updated_at; end if;
    return new;
end;
$function$;

create function woorisseum_private.reject_shopping_hard_delete()
returns trigger language plpgsql set search_path = ''
as $function$
begin
    raise exception 'Shopping records require a tombstone, not a hard delete';
end;
$function$;

create trigger shopping_lists_stamp before insert or update on public.shopping_lists
    for each row execute function woorisseum_private.stamp_shopping_list();
create trigger shopping_categories_stamp before insert or update on public.shopping_categories
    for each row execute function woorisseum_private.stamp_shopping_category();
create trigger shopping_items_stamp before insert or update on public.shopping_items
    for each row execute function woorisseum_private.stamp_shopping_item();
create trigger shopping_lists_no_hard_delete before delete on public.shopping_lists
    for each row execute function woorisseum_private.reject_shopping_hard_delete();
create trigger shopping_categories_no_hard_delete before delete on public.shopping_categories
    for each row execute function woorisseum_private.reject_shopping_hard_delete();
create trigger shopping_items_no_hard_delete before delete on public.shopping_items
    for each row execute function woorisseum_private.reject_shopping_hard_delete();

alter table public.shopping_lists enable row level security;
alter table public.shopping_categories enable row level security;
alter table public.shopping_items enable row level security;

revoke all on table public.shopping_lists, public.shopping_categories, public.shopping_items
    from public, anon, authenticated;
grant select on table public.shopping_lists, public.shopping_categories, public.shopping_items to authenticated;

-- 정규화·트리거 함수는 내부 전용이다. 후속 쓰기 RPC의 소유자 권한으로 호출한다.
revoke all on function woorisseum_private.shopping_trim(text) from public, anon, authenticated;
revoke all on function woorisseum_private.stamp_shopping_list(),
    woorisseum_private.stamp_shopping_category(), woorisseum_private.stamp_shopping_item(),
    woorisseum_private.reject_shopping_hard_delete() from public, anon, authenticated;

-- 삭제 표시 행도 같은 구성원에게만 보인다. 후속 동기화가 삭제를 전파할 때 사용한다.
-- 미인증 anon 역할과 Supabase 익명 로그인 후의 authenticated 역할은 구분한다.
create policy shopping_lists_read_current on public.shopping_lists for select to authenticated
    using (household_id = (select woorisseum_private.current_household_id()));
create policy shopping_categories_read_current on public.shopping_categories for select to authenticated
    using (household_id = (select woorisseum_private.current_household_id()));
create policy shopping_items_read_current on public.shopping_items for select to authenticated
    using (household_id = (select woorisseum_private.current_household_id()));

-- Realtime publication·쓰기 RPC·Room·프로필·초대 데이터는 변경하지 않는다.
commit;

select c.relname as table_name, c.relrowsecurity as rls_enabled,
    has_table_privilege('authenticated', c.oid, 'SELECT') as authenticated_can_read,
    has_table_privilege('authenticated', c.oid, 'INSERT,UPDATE,DELETE,TRUNCATE') as authenticated_can_write,
    has_table_privilege('anon', c.oid, 'SELECT,INSERT,UPDATE,DELETE,TRUNCATE') as anon_has_access
from pg_catalog.pg_class c
join pg_catalog.pg_namespace n on n.oid = c.relnamespace
where n.nspname = 'public' and c.relname in ('shopping_lists', 'shopping_categories', 'shopping_items')
order by c.relname;
