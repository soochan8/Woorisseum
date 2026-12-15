-- 영수증 구매 기록·기존 완료 기록 보완. 사진·OCR 원문·카드 정보는 받지 않는다.
-- SQL Editor 새 Query / Role=postgres. 먼저 20261214000100_shopping_history_titles.sql 적용.
begin;
do $preflight$
begin
    if current_user <> 'postgres' then raise exception 'Run as postgres'; end if;
    if to_regprocedure('public.get_shared_shopping_trip_v1(uuid,uuid)') is null or
        to_regprocedure('woorisseum_private.seal_field_v1(text,text)') is null then
        raise exception 'Apply shopping history titles and private data encryption first'; end if;
end;
$preflight$;

create table public.shopping_trip_receipts (
    household_id uuid not null,
    trip_id uuid not null,
    payload_cipher text not null check(left(payload_cipher,7)='wse:v1:'),
    revision bigint not null check(revision>=1),
    primary key(household_id,trip_id),
    foreign key(household_id,trip_id) references public.shopping_trips(household_id,id) on delete restrict
);
alter table public.shopping_trip_receipts enable row level security;
revoke all on public.shopping_trip_receipts from public,anon,authenticated;
grant select on public.shopping_trip_receipts to authenticated;
create policy shopping_trip_receipts_read on public.shopping_trip_receipts for select to authenticated
    using(household_id=(select woorisseum_private.current_household_id()));
alter table woorisseum_private.shopping_requests drop constraint shopping_requests_operation_check;
alter table woorisseum_private.shopping_requests add constraint shopping_requests_operation_check
    check(operation in ('INITIALIZE','ADD_ITEM','UPDATE_ITEM','SET_PURCHASED','DELETE_ITEM',
        'ADD_CATEGORY','RENAME_CATEGORY','DELETE_CATEGORY','MOVE_CATEGORY','FINISH','RENAME_TRIP','SAVE_RECEIPT'));

-- 앱 검증과 별개로 허용 필드·정수 금액·문자 길이·ID·참조 쌍을 서버에서 검증한다.
create function woorisseum_private.valid_shopping_receipt_v1(p jsonb)
returns boolean language plpgsql immutable set search_path='' as $fn$
declare v jsonb; k text; value text; d date;
begin
    if p is null or jsonb_typeof(p)<>'object' or p-array['merchant','purchasedOn','total','items']<>'{}'::jsonb
        or not p ?& array['merchant','purchasedOn','total','items'] then return false; end if;
    if jsonb_typeof(p->'merchant') not in ('null','string') or
        (p->>'merchant' is not null and (char_length(p->>'merchant') not between 1 and 100 or p->>'merchant'<>woorisseum_private.shopping_trim(p->>'merchant'))) then return false; end if;
    if jsonb_typeof(p->'purchasedOn')<>'string' or p->>'purchasedOn' !~ '^\d{4}-\d{2}-\d{2}$' then return false; end if;
    d:=(p->>'purchasedOn')::date;
    if d not between date '1900-01-01' and date '9999-12-31' then return false; end if;
    if jsonb_typeof(p->'total')<>'null' and (jsonb_typeof(p->'total')<>'number' or p->>'total' !~ '^\d{1,12}$') then return false; end if;
    if jsonb_typeof(p->'items')<>'array' or jsonb_array_length(p->'items') not between 1 and 100 then return false; end if;
    for v in select * from jsonb_array_elements(p->'items') loop
        if jsonb_typeof(v)<>'object' or v-array['id','name','amount','quantity','memo','categoryId','categoryName']<>'{}'::jsonb
            or not v ?& array['id','name','amount','quantity','memo','categoryId','categoryName'] then return false; end if;
        if jsonb_typeof(v->'id')<>'string' or v->>'id' !~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' then return false; end if;
        if jsonb_typeof(v->'amount')<>'null' and (jsonb_typeof(v->'amount')<>'number' or v->>'amount' !~ '^\d{1,12}$') then return false; end if;
        foreach k in array array['name','quantity','memo','categoryName'] loop
            value:=v->>k;
            if jsonb_typeof(v->k) not in ('null','string') or
                (value is not null and (char_length(value) not between 1 and 100 or value<>woorisseum_private.shopping_trim(value))) then return false; end if;
        end loop;
        if v->>'name' is null or ((v->>'categoryId' is null)<>(v->>'categoryName' is null)) then return false; end if;
        if jsonb_typeof(v->'categoryId') not in ('null','string') or (v->>'categoryId' is not null and v->>'categoryId' !~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$') then return false; end if;
    end loop;
    if (select count(distinct e->>'id') from jsonb_array_elements(p->'items') e)<>jsonb_array_length(p->'items') then return false; end if;
    if exists(select 1 from jsonb_array_elements(p->'items') e where e->>'categoryId' is not null
        group by e->>'categoryId' having count(distinct e->>'categoryName')>1) then return false; end if;
    return true;
exception when invalid_datetime_format or datetime_field_overflow then return false;
end;
$fn$;
revoke all on function woorisseum_private.valid_shopping_receipt_v1(jsonb) from public,anon,authenticated,service_role;

create or replace function woorisseum_private.shopping_trip_json_v1(p public.shopping_trips)
returns jsonb language sql stable security definer set search_path='' as $fn$
    select jsonb_build_object('id',p.id,'completed_at',p.completed_at,
        'title',woorisseum_private.open_field_v1(t.title_cipher,'shopping-trip:'||p.household_id||':'||p.id||':title'),
        'revision',coalesce(t.revision,0),
        'receipt',woorisseum_private.open_field_v1(r.payload_cipher,'shopping-receipt:'||p.household_id||':'||p.id)::jsonb,
        'receipt_revision',coalesce(r.revision,0),
        'items',coalesce((select jsonb_agg(to_jsonb(i) order by i.position,i.id) from public.shopping_trip_items i
            where i.household_id=p.household_id and i.trip_id=p.id),'[]'::jsonb))
    from (select 1) s left join public.shopping_trip_titles t on t.household_id=p.household_id and t.trip_id=p.id
        left join public.shopping_trip_receipts r on r.household_id=p.household_id and r.trip_id=p.id;
$fn$;

create function public.save_shared_shopping_receipt_v1(p_household_id uuid,p_request_id uuid,p_trip_id uuid,
    p_create_trip boolean,p_expected_revision bigint,p_receipt jsonb)
returns jsonb language plpgsql volatile security definer set search_path='' as $fn$
declare
    v_user uuid:=auth.uid(); v_home uuid; v_list public.shopping_lists%rowtype;
    v_receipt public.shopping_trip_receipts%rowtype; v_request woorisseum_private.shopping_requests%rowtype;
    v_payload jsonb; v_result jsonb; v_context text; v_changed boolean; v_revision bigint;
begin
    if v_user is null or not exists(select 1 from auth.users where id=v_user) then
        raise exception using errcode='42501',message='Authentication required'; end if;
    if p_household_id is null or p_request_id is null or p_trip_id is null or p_create_trip is null
        or p_expected_revision is null or p_expected_revision<0 or p_expected_revision=9223372036854775807
        or p_create_trip and p_expected_revision<>0 or not woorisseum_private.valid_shopping_receipt_v1(p_receipt) then
        return woorisseum_private.shopping_failure('INVALID_ARGUMENT','receipt'); end if;
    perform woorisseum_private.lock_users(array[v_user]);
    select household_id into v_home from public.household_members where user_id=v_user;
    if v_home is distinct from p_household_id then return woorisseum_private.shopping_failure('HOUSEHOLD_UNAVAILABLE'); end if;
    perform id from public.households where id=p_household_id and closed_at is null for update;
    if not found or not exists(select 1 from public.household_members where user_id=v_user and household_id=p_household_id) then
        return woorisseum_private.shopping_failure('HOUSEHOLD_UNAVAILABLE'); end if;
    select * into v_list from public.shopping_lists where household_id=p_household_id for update;
    v_payload:=jsonb_build_object('trip_id',p_trip_id,'create_trip',p_create_trip,'expected_revision',p_expected_revision,'receipt',p_receipt);
    v_context:='shopping-receipt-request:'||v_user||':'||p_request_id;
    select * into v_request from woorisseum_private.shopping_requests where user_id=v_user and request_id=p_request_id;
    if found then
        if v_request.household_id is distinct from p_household_id or v_request.operation<>'SAVE_RECEIPT' then
            return woorisseum_private.shopping_failure('REQUEST_ID_REUSED','request_id'); end if;
        if woorisseum_private.open_field_v1(v_request.payload->>'_wse_v1',v_context)::jsonb is distinct from v_payload then
            return woorisseum_private.shopping_failure('REQUEST_ID_REUSED','request_id'); end if;
        return v_request.result;
    end if;
    if v_list.household_id is null or not v_list.categories_initialized then return woorisseum_private.shopping_failure('LIST_NOT_INITIALIZED'); end if;
    if p_create_trip then
        if exists(select 1 from public.shopping_trips where household_id=p_household_id and id=p_trip_id) then
            return woorisseum_private.shopping_failure('VERSION_CONFLICT'); end if;
    elsif not exists(select 1 from public.shopping_trips where household_id=p_household_id and id=p_trip_id) then
        return woorisseum_private.shopping_failure('TRIP_NOT_FOUND'); end if;
    select * into v_receipt from public.shopping_trip_receipts where household_id=p_household_id and trip_id=p_trip_id;
    if coalesce(v_receipt.revision,0)<>p_expected_revision then return woorisseum_private.shopping_failure('VERSION_CONFLICT'); end if;
    v_changed:=woorisseum_private.open_field_v1(v_receipt.payload_cipher,'shopping-receipt:'||p_household_id||':'||p_trip_id)::jsonb is distinct from p_receipt;
    v_revision:=v_list.revision;
    if v_changed then
        if v_list.revision=9223372036854775807 or v_list.history_revision=9223372036854775807 then
            return woorisseum_private.shopping_failure('INVALID_ARGUMENT'); end if;
        if p_create_trip then
            insert into public.shopping_trips(household_id,id,completed_by) values(p_household_id,p_trip_id,v_user);
            insert into public.shopping_trip_items(household_id,trip_id,id,position,name,quantity,memo,category_id,category_name)
                select p_household_id,p_trip_id,(e->>'id')::uuid,ordinality-1,e->>'name',e->>'quantity',e->>'memo',
                    (e->>'categoryId')::uuid,e->>'categoryName' from jsonb_array_elements(p_receipt->'items') with ordinality t(e,ordinality);
        end if;
        insert into public.shopping_trip_receipts(household_id,trip_id,payload_cipher,revision)
            values(p_household_id,p_trip_id,woorisseum_private.seal_field_v1(p_receipt::text,'shopping-receipt:'||p_household_id||':'||p_trip_id),p_expected_revision+1)
            on conflict(household_id,trip_id) do update set payload_cipher=excluded.payload_cipher,revision=excluded.revision;
        update public.shopping_lists set history_revision=history_revision+1 where household_id=p_household_id returning revision into v_revision;
    end if;
    v_result:=jsonb_build_object('ok',true,'error',null,'data',jsonb_build_object('household_id',p_household_id,
        'request_id',p_request_id,'operation','SAVE_RECEIPT','changed',v_changed,'list_revision',v_revision));
    insert into woorisseum_private.shopping_requests(user_id,request_id,household_id,operation,payload,result)
        values(v_user,p_request_id,p_household_id,'SAVE_RECEIPT',
            jsonb_build_object('_wse_v1',woorisseum_private.seal_field_v1(v_payload::text,v_context)),v_result);
    return v_result;
end;
$fn$;
revoke all on function public.save_shared_shopping_receipt_v1(uuid,uuid,uuid,boolean,bigint,jsonb) from public,anon,authenticated;
grant execute on function public.save_shared_shopping_receipt_v1(uuid,uuid,uuid,boolean,bigint,jsonb) to authenticated;
commit;
select p.proname as function_name,
    has_function_privilege('authenticated',p.oid,'EXECUTE') as authenticated_can_execute,
    has_function_privilege('anon',p.oid,'EXECUTE') as anon_can_execute
from pg_proc p join pg_namespace n on n.oid=p.pronamespace where n.nspname='public' and p.proname='save_shared_shopping_receipt_v1';
