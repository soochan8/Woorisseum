-- 완료 기록 삭제. 현재 장보기·지출은 변경하지 않는다. Role=postgres / 새 Query 전체 실행.
-- 먼저 20261214000200_shopping_receipts.sql까지 적용한다.
begin;
do $preflight$
begin
    if current_user<>'postgres' then raise exception 'Run as postgres'; end if;
    if to_regclass('public.shopping_trip_receipts') is null then raise exception 'Apply shopping receipts first'; end if;
end;
$preflight$;
create table woorisseum_private.shopping_trip_deletions (
    household_id uuid not null references public.households(id) on delete restrict,
    trip_id uuid not null,
    deleted_at timestamptz not null default clock_timestamp(),
    deleted_by uuid not null references public.profiles(user_id) on delete restrict,
    primary key(household_id,trip_id)
);
revoke all on woorisseum_private.shopping_trip_deletions from public,anon,authenticated;

-- 구매 스냅샷 수정 금지는 유지하고, 삭제 RPC가 먼저 남긴 삭제 표식이 있을 때만 제거한다.
create or replace function woorisseum_private.reject_shopping_history_change()
returns trigger language plpgsql set search_path='' as $fn$
declare v_id uuid;
begin
    if tg_op='DELETE' then
        if tg_table_name='shopping_trips' then v_id:=old.id; else v_id:=old.trip_id; end if;
        if exists(select 1 from woorisseum_private.shopping_trip_deletions d where d.household_id=old.household_id and d.trip_id=v_id) then return old; end if;
    end if;
    raise exception 'Shopping completion history is immutable';
end;
$fn$;
alter table woorisseum_private.shopping_requests drop constraint shopping_requests_operation_check;
alter table woorisseum_private.shopping_requests add constraint shopping_requests_operation_check
    check(operation in ('INITIALIZE','ADD_ITEM','UPDATE_ITEM','SET_PURCHASED','DELETE_ITEM',
        'ADD_CATEGORY','RENAME_CATEGORY','DELETE_CATEGORY','MOVE_CATEGORY','FINISH','RENAME_TRIP','SAVE_RECEIPT','DELETE_TRIP'));

create function public.delete_shared_shopping_trip_v1(p_household_id uuid,p_request_id uuid,p_trip_id uuid,
    p_title_revision bigint,p_receipt_revision bigint)
returns jsonb language plpgsql volatile security definer set search_path='' as $fn$
declare
    v_user uuid:=auth.uid(); v_home uuid; v_list public.shopping_lists%rowtype;
    v_request woorisseum_private.shopping_requests%rowtype; v_payload jsonb; v_result jsonb; v_changed boolean; v_revision bigint;
begin
    if v_user is null or not exists(select 1 from auth.users where id=v_user) then
        raise exception using errcode='42501',message='Authentication required'; end if;
    if p_household_id is null or p_request_id is null or p_trip_id is null
        or p_title_revision is null or p_receipt_revision is null or p_title_revision<0 or p_receipt_revision<0 then
        return woorisseum_private.shopping_failure('INVALID_ARGUMENT'); end if;
    perform woorisseum_private.lock_users(array[v_user]);
    select household_id into v_home from public.household_members where user_id=v_user;
    if v_home is distinct from p_household_id then return woorisseum_private.shopping_failure('HOUSEHOLD_UNAVAILABLE'); end if;
    perform id from public.households where id=p_household_id and closed_at is null for update;
    if not found or not exists(select 1 from public.household_members where user_id=v_user and household_id=p_household_id) then
        return woorisseum_private.shopping_failure('HOUSEHOLD_UNAVAILABLE'); end if;
    select * into v_list from public.shopping_lists where household_id=p_household_id for update;
    if v_list.household_id is null then return woorisseum_private.shopping_failure('LIST_NOT_INITIALIZED'); end if;
    v_payload:=jsonb_build_object('trip_id',p_trip_id,'title_revision',p_title_revision,'receipt_revision',p_receipt_revision);
    select * into v_request from woorisseum_private.shopping_requests where user_id=v_user and request_id=p_request_id;
    if found then
        if v_request.household_id is distinct from p_household_id or v_request.operation<>'DELETE_TRIP' or v_request.payload is distinct from v_payload then
            return woorisseum_private.shopping_failure('REQUEST_ID_REUSED'); end if;
        return v_request.result;
    end if;
    v_changed:=not exists(select 1 from woorisseum_private.shopping_trip_deletions where household_id=p_household_id and trip_id=p_trip_id);
    v_revision:=v_list.revision;
    if v_changed then
        if not exists(select 1 from public.shopping_trips where household_id=p_household_id and id=p_trip_id) then
            return woorisseum_private.shopping_failure('TRIP_NOT_FOUND'); end if;
        if coalesce((select revision from public.shopping_trip_titles where household_id=p_household_id and trip_id=p_trip_id),0)<>p_title_revision
            or coalesce((select revision from public.shopping_trip_receipts where household_id=p_household_id and trip_id=p_trip_id),0)<>p_receipt_revision then
            return woorisseum_private.shopping_failure('VERSION_CONFLICT'); end if;
        if v_list.revision=9223372036854775807 or v_list.history_revision=9223372036854775807 then
            return woorisseum_private.shopping_failure('INVALID_ARGUMENT'); end if;
        insert into woorisseum_private.shopping_trip_deletions(household_id,trip_id,deleted_by) values(p_household_id,p_trip_id,v_user);
        delete from public.shopping_trip_receipts where household_id=p_household_id and trip_id=p_trip_id;
        delete from public.shopping_trip_titles where household_id=p_household_id and trip_id=p_trip_id;
        delete from public.shopping_trip_items where household_id=p_household_id and trip_id=p_trip_id;
        delete from public.shopping_trips where household_id=p_household_id and id=p_trip_id;
        update public.shopping_lists set history_revision=history_revision+1 where household_id=p_household_id returning revision into v_revision;
    end if;
    v_result:=jsonb_build_object('ok',true,'error',null,'data',jsonb_build_object('household_id',p_household_id,
        'request_id',p_request_id,'operation','DELETE_TRIP','changed',v_changed,'list_revision',v_revision));
    insert into woorisseum_private.shopping_requests(user_id,request_id,household_id,operation,payload,result)
        values(v_user,p_request_id,p_household_id,'DELETE_TRIP',v_payload,v_result);
    return v_result;
end;
$fn$;
revoke all on function public.delete_shared_shopping_trip_v1(uuid,uuid,uuid,bigint,bigint) from public,anon,authenticated;
grant execute on function public.delete_shared_shopping_trip_v1(uuid,uuid,uuid,bigint,bigint) to authenticated;

-- 삭제한 ID를 새 등록 요청으로 재생성할 수 없게 한다. 기존 성공 요청의 영수증 재조회는 허용한다.
create or replace function public.save_shared_shopping_receipt_v1(p_household_id uuid,p_request_id uuid,p_trip_id uuid,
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
    if exists(select 1 from woorisseum_private.shopping_trip_deletions where household_id=p_household_id and trip_id=p_trip_id) then
        return woorisseum_private.shopping_failure('TRIP_NOT_FOUND'); end if;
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

commit;
select has_function_privilege('authenticated','public.delete_shared_shopping_trip_v1(uuid,uuid,uuid,bigint,bigint)','EXECUTE') as authenticated_can_execute,
    has_function_privilege('anon','public.delete_shared_shopping_trip_v1(uuid,uuid,uuid,bigint,bigint)','EXECUTE') as anon_can_execute;
