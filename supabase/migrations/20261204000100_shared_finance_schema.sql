-- 공동 지출·카드 1차. 기존 household/장보기 마이그레이션 이후 Role=postgres에서 전체 실행.
-- 개인 Room 기록은 변경하거나 자동 업로드하지 않는다. 기존 서버 테이블도 삭제하지 않는다.
begin;
do $preflight$
begin
    if current_user <> 'postgres' then raise exception 'Run as postgres'; end if;
    if to_regprocedure('woorisseum_private.lock_users(uuid[])') is null
       or to_regprocedure('woorisseum_private.household_has_business_data(uuid)') is null then
        raise exception 'Apply household migrations first';
    end if;
end;
$preflight$;

-- Kotlin trim과 동일하게 일반 공백·탭·줄바꿈·Unicode 공백을 정리한다.
create function woorisseum_private.finance_trim(p_value text)
returns text language sql immutable strict set search_path = '' as $fn$
    select btrim(p_value,
        U&'\0009\000A\000B\000C\000D\0020\0085\00A0\1680\2000\2001\2002\2003\2004\2005\2006\2007\2008\2009\200A\2028\2029\202F\205F\3000');
$fn$;

-- 이벤트에는 금액·프로필을 싣지 않고 버전 변경만 발행한다.
create table public.finance_workspaces (
    household_id uuid primary key references public.households(id) on delete restrict,
    revision bigint not null default 1 check (revision >= 1)
);

-- 가져온 과거 기록에는 현재 구성원이 아닌 ID/미지정 값이 있을 수 있다.
-- 신규 입력의 소유자·지출자 검증은 RPC에서 현재 구성원을 기준으로 수행한다.
create function woorisseum_private.finance_person_valid(p_person jsonb)
returns boolean language sql immutable set search_path = '' as $fn$
    select p_person is null or (
        jsonb_typeof(p_person) = 'object'
        and jsonb_typeof(p_person->'user_id') = 'string'
        and length(p_person->>'user_id') > 0
        and (not p_person ? 'name' or p_person->'name' = 'null'::jsonb or jsonb_typeof(p_person->'name') = 'string')
        and (not p_person ? 'emoji' or p_person->'emoji' = 'null'::jsonb
            or p_person->>'emoji' in ('CAT','DOG','RABBIT','BEAR','FOX','PANDA','FROG','PENGUIN'))
    ) is true;
$fn$;

create table public.shared_cards (
    household_id uuid not null references public.households(id) on delete restrict,
    id uuid not null default gen_random_uuid(),
    alias text not null check (woorisseum_private.finance_trim(alias) <> ''),
    issuer text not null check (woorisseum_private.finance_trim(issuer) <> ''),
    owner_snapshot jsonb check (woorisseum_private.finance_person_valid(owner_snapshot)),
    kind text check (kind in ('CREDIT','DEBIT')),
    revision bigint not null default 1 check (revision >= 1),
    created_by uuid not null references public.profiles(user_id) on delete restrict,
    updated_by uuid not null references public.profiles(user_id) on delete restrict,
    created_at timestamptz not null default clock_timestamp(),
    updated_at timestamptz not null default clock_timestamp(),
    deleted_at timestamptz,
    primary key (household_id,id),
    foreign key (household_id) references public.finance_workspaces(household_id) on delete restrict
);
create table public.shared_expenses (
    household_id uuid not null references public.households(id) on delete restrict,
    id uuid not null default gen_random_uuid(),
    amount bigint not null check (amount > 0),
    spent_on date not null check (isfinite(spent_on)),
    merchant text,
    memo text,
    category text not null check (category in ('FIXED','VARIABLE','IMPULSE')),
    payment_type text not null check (payment_type in ('CASH','BANK_TRANSFER','CARD')),
    card_id uuid,
    card_snapshot jsonb,
    spender_snapshot jsonb check (woorisseum_private.finance_person_valid(spender_snapshot)),
    revision bigint not null default 1 check (revision >= 1),
    created_by uuid not null references public.profiles(user_id) on delete restrict,
    updated_by uuid not null references public.profiles(user_id) on delete restrict,
    created_at timestamptz not null default clock_timestamp(),
    updated_at timestamptz not null default clock_timestamp(),
    deleted_at timestamptz,
    primary key (household_id,id),
    foreign key (household_id) references public.finance_workspaces(household_id) on delete restrict,
    foreign key (household_id,card_id) references public.shared_cards(household_id,id) on delete restrict,
    constraint shared_expenses_payment_valid check ((
        (payment_type = 'CARD' and card_id is not null and jsonb_typeof(card_snapshot) = 'object'
            and jsonb_typeof(card_snapshot->'alias') = 'string'
            and jsonb_typeof(card_snapshot->'issuer') = 'string')
        or (payment_type <> 'CARD' and card_id is null and card_snapshot is null)
    ) is true)
);
create index shared_expenses_month on public.shared_expenses(household_id,spent_on desc,id desc)
    where deleted_at is null;
create index shared_expenses_card on public.shared_expenses(household_id,card_id) where card_id is not null;

-- 응답 유실 시 동일 요청을 재전송한다. 영수증·가져오기 매핑은 삭제 후에도 유지한다.
create table woorisseum_private.finance_requests (
    user_id uuid not null references public.profiles(user_id) on delete restrict,
    request_id uuid not null,
    household_id uuid not null references public.households(id) on delete restrict,
    operation text not null,
    payload jsonb not null,
    result jsonb not null,
    primary key (user_id,request_id)
);
create table woorisseum_private.finance_imports (
    household_id uuid not null references public.households(id) on delete restrict,
    user_id uuid not null references public.profiles(user_id) on delete restrict,
    entity text not null check (entity in ('CARD','EXPENSE')),
    source_id text not null check (source_id <> ''),
    remote_id uuid not null,
    primary key (household_id,user_id,entity,source_id)
);

-- 앱 권한으로 직접 DML/물리 삭제 불가. 과거 카드·지출 스냅샷은 카드 변경/삭제와 독립적이다.
create function woorisseum_private.finance_no_hard_delete()
returns trigger language plpgsql set search_path = '' as $fn$
begin
    raise exception using errcode='23514',message='Use finance tombstones';
end;
$fn$;
create trigger shared_cards_no_hard_delete before delete on public.shared_cards
    for each row execute function woorisseum_private.finance_no_hard_delete();
create trigger shared_expenses_no_hard_delete before delete on public.shared_expenses
    for each row execute function woorisseum_private.finance_no_hard_delete();

alter table public.finance_workspaces enable row level security;
alter table public.shared_cards enable row level security;
alter table public.shared_expenses enable row level security;
alter table woorisseum_private.finance_requests enable row level security;
alter table woorisseum_private.finance_imports enable row level security;
revoke all on table public.finance_workspaces, public.shared_cards, public.shared_expenses,
    woorisseum_private.finance_requests, woorisseum_private.finance_imports from public,anon,authenticated;
grant select on table public.finance_workspaces, public.shared_cards, public.shared_expenses to authenticated;
create policy finance_workspaces_read_member on public.finance_workspaces for select to authenticated
    using (household_id = (select woorisseum_private.current_household_id()));
create policy shared_cards_read_member on public.shared_cards for select to authenticated
    using (household_id = (select woorisseum_private.current_household_id()));
create policy shared_expenses_read_member on public.shared_expenses for select to authenticated
    using (household_id = (select woorisseum_private.current_household_id()));
revoke all on function woorisseum_private.finance_trim(text),woorisseum_private.finance_person_valid(jsonb),
    woorisseum_private.finance_no_hard_delete() from public,anon,authenticated;
-- 기존 household_has_business_data는 household FK를 탐색하므로 이 테이블도 자동 보호한다.
commit;
select c.relname as table_name,c.relrowsecurity as rls_enabled,
    has_table_privilege('authenticated',c.oid,'INSERT,UPDATE,DELETE,TRUNCATE') as authenticated_can_write,
    has_table_privilege('anon',c.oid,'SELECT,INSERT,UPDATE,DELETE,TRUNCATE') as anon_has_access
from pg_catalog.pg_class c join pg_catalog.pg_namespace n on n.oid=c.relnamespace
where n.nspname='public' and c.relname in ('finance_workspaces','shared_cards','shared_expenses')
order by c.relname;
