-- 장보기 기록: 요약·상세 조회와 제목 변경. 기존 구매 스냅샷은 수정하지 않는다.
-- Supabase SQL Editor 새 Query / Role=postgres에서 전체 실행.
begin;
do $preflight$
begin
    if current_user <> 'postgres' then raise exception 'Run as postgres'; end if;
    if to_regclass('public.shopping_trips') is null or
        to_regprocedure('woorisseum_private.seal_field_v1(text,text)') is null then
        raise exception 'Apply shopping completion and private data encryption migrations first';
    end if;
end;
$preflight$;

-- 수정 가능한 제목은 불변 구매 기록과 별도로 보관한다.
create table public.shopping_trip_titles (
    household_id uuid not null,
    trip_id uuid not null,
    title_cipher text check (title_cipher is null or left(title_cipher,7)='wse:v1:'),
    revision bigint not null check (revision>=1),
    primary key(household_id,trip_id),
    foreign key(household_id,trip_id) references public.shopping_trips(household_id,id) on delete restrict
);
alter table public.shopping_trip_titles enable row level security;
revoke all on public.shopping_trip_titles from public,anon,authenticated;
grant select on public.shopping_trip_titles to authenticated;
create policy shopping_trip_titles_read on public.shopping_trip_titles for select to authenticated
    using(household_id=(select woorisseum_private.current_household_id()));
alter table public.shopping_lists add column history_revision bigint not null default 0 check(history_revision>=0);
alter table woorisseum_private.shopping_requests drop constraint shopping_requests_operation_check;
alter table woorisseum_private.shopping_requests add constraint shopping_requests_operation_check
    check(operation in ('INITIALIZE','ADD_ITEM','UPDATE_ITEM','SET_PURCHASED','DELETE_ITEM',
        'ADD_CATEGORY','RENAME_CATEGORY','DELETE_CATEGORY','MOVE_CATEGORY','FINISH','RENAME_TRIP'));

create function woorisseum_private.shopping_trip_json_v1(p public.shopping_trips)
returns jsonb language sql stable security definer set search_path='' as $function$
    select jsonb_build_object('id',p.id,'completed_at',p.completed_at,
        'title',woorisseum_private.open_field_v1(t.title_cipher,'shopping-trip:'||p.household_id||':'||p.id||':title'),
        'revision',coalesce(t.revision,0),
        'items',coalesce((select jsonb_agg(to_jsonb(i) order by i.position,i.id) from public.shopping_trip_items i
            where i.household_id=p.household_id and i.trip_id=p.id),'[]'::jsonb))
    from (select 1) s left join public.shopping_trip_titles t on t.household_id=p.household_id and t.trip_id=p.id;
$function$;
revoke all on function woorisseum_private.shopping_trip_json_v1(public.shopping_trips) from public,anon,authenticated,service_role;

create or replace function public.get_shared_shopping_history_v1(p_household_id uuid,p_before_at timestamptz default null,
    p_before_id uuid default null,p_limit integer default 20)
returns jsonb language plpgsql stable security definer set search_path=''
as $function$
declare v_result jsonb;
begin
    if auth.uid() is null then raise exception using errcode='42501',message='Authentication required'; end if;
    if p_household_id is null or p_limit is null or p_limit not between 1 and 50
        or (p_before_at is null)<>(p_before_id is null) then
        return woorisseum_private.shopping_failure('INVALID_ARGUMENT','cursor');
    end if;
    with page as materialized (
        select * from public.shopping_trips where household_id=p_household_id
          and (p_before_at is null or (completed_at,id)<(p_before_at,p_before_id))
        order by completed_at desc,id desc limit p_limit+1
    )
    select jsonb_build_object('ok',true,'error',null,'data',jsonb_build_object('household_id',h.id,
        'has_more',(select count(*)>p_limit from page),
        'trips',coalesce((select jsonb_agg(woorisseum_private.shopping_trip_json_v1(t::public.shopping_trips) order by t.completed_at desc,t.id desc)
            from (select * from page order by completed_at desc,id desc limit p_limit) t),'[]'::jsonb)))
    into v_result from public.household_members m join public.households h on h.id=m.household_id
    where m.user_id=auth.uid() and h.id=p_household_id and h.closed_at is null;
    return coalesce(v_result,woorisseum_private.shopping_failure('HOUSEHOLD_UNAVAILABLE'));
end;
$function$;

create or replace function public.get_shared_shopping_list_v1(p_household_id uuid)
returns jsonb language plpgsql stable security definer set search_path = ''
as $function$
declare v_result jsonb;
begin
    if auth.uid() is null then raise exception using errcode='42501',message='Authentication required'; end if;
    if p_household_id is null then return woorisseum_private.shopping_failure('INVALID_ARGUMENT','household_id'); end if;
    select jsonb_build_object('ok',true,'error',null,'data',jsonb_build_object(
        'household_id',h.id,'revision',coalesce(l.revision,0),'categories_initialized',coalesce(l.categories_initialized,false),
        'history_revision',coalesce(l.history_revision,0),'completion_available',true,'trip_count',(select count(*) from public.shopping_trips where household_id=h.id),
        'categories',coalesce((select jsonb_agg(woorisseum_private.shopping_category_json(c) order by c.position,c.id)
            from public.shopping_categories c where c.household_id=h.id and c.deleted_at is null),'[]'::jsonb),
        'items',coalesce((select jsonb_agg(woorisseum_private.shopping_item_json(i) order by i.created_at,i.id)
            from public.shopping_items i where i.household_id=h.id and i.deleted_at is null),'[]'::jsonb)))
    into v_result
    from public.household_members m join public.households h on h.id=m.household_id
    left join public.shopping_lists l on l.household_id=h.id
    where m.user_id=auth.uid() and h.id=p_household_id and h.closed_at is null;
    return coalesce(v_result,woorisseum_private.shopping_failure('HOUSEHOLD_UNAVAILABLE'));
end;
$function$;


create function public.get_shared_shopping_trip_v1(p_household_id uuid,p_trip_id uuid)
returns jsonb language plpgsql stable security definer set search_path='' as $function$
declare v_result jsonb;
begin
    if auth.uid() is null then raise exception using errcode='42501',message='Authentication required'; end if;
    if p_household_id is null or p_trip_id is null then return woorisseum_private.shopping_failure('INVALID_ARGUMENT'); end if;
    if not exists(select 1 from public.household_members m join public.households h on h.id=m.household_id
        where m.user_id=auth.uid() and h.id=p_household_id and h.closed_at is null) then
        return woorisseum_private.shopping_failure('HOUSEHOLD_UNAVAILABLE');
    end if;
    select jsonb_build_object('ok',true,'error',null,'data',woorisseum_private.shopping_trip_json_v1(t))
        into v_result from public.shopping_trips t where household_id=p_household_id and id=p_trip_id;
    return coalesce(v_result,woorisseum_private.shopping_failure('TRIP_NOT_FOUND'));
end;
$function$;

create function public.rename_shared_shopping_trip_v1(p_household_id uuid,p_request_id uuid,
    p_trip_id uuid,p_title text,p_expected_revision bigint)
returns jsonb language plpgsql volatile security definer set search_path='' as $function$
declare
    v_user uuid:=auth.uid(); v_home uuid; v_title text:=nullif(woorisseum_private.shopping_trim(p_title),'');
    v_current public.shopping_trip_titles%rowtype; v_list public.shopping_lists%rowtype;
    v_receipt woorisseum_private.shopping_requests%rowtype; v_payload jsonb; v_result jsonb;
    v_context text; v_changed boolean; v_revision bigint;
begin
    if v_user is null or not exists(select 1 from auth.users where id=v_user) then
        raise exception using errcode='42501',message='Authentication required'; end if;
    if p_household_id is null or p_request_id is null or p_trip_id is null
        or p_expected_revision is null or p_expected_revision<0 or p_expected_revision=9223372036854775807
        or char_length(v_title)>100 then return woorisseum_private.shopping_failure('INVALID_ARGUMENT','title'); end if;
    perform woorisseum_private.lock_users(array[v_user]);
    select household_id into v_home from public.household_members where user_id=v_user;
    if v_home is distinct from p_household_id then return woorisseum_private.shopping_failure('HOUSEHOLD_UNAVAILABLE'); end if;
    perform id from public.households where id=p_household_id and closed_at is null for update;
    if not found or not exists(select 1 from public.household_members where user_id=v_user and household_id=p_household_id) then
        return woorisseum_private.shopping_failure('HOUSEHOLD_UNAVAILABLE'); end if;
    select * into v_list from public.shopping_lists where household_id=p_household_id for update;
    v_context:='shopping-title-request:'||v_user||':'||p_request_id||':payload';
    v_payload:=jsonb_build_object('trip_id',p_trip_id,'title',v_title,'expected_revision',p_expected_revision);
    select * into v_receipt from woorisseum_private.shopping_requests where user_id=v_user and request_id=p_request_id;
    if found then
        if v_receipt.household_id is distinct from p_household_id or v_receipt.operation<>'RENAME_TRIP' then
            return woorisseum_private.shopping_failure('REQUEST_ID_REUSED','request_id'); end if;
        if woorisseum_private.open_field_v1(v_receipt.payload->>'_wse_v1',v_context)::jsonb is distinct from v_payload then
            return woorisseum_private.shopping_failure('REQUEST_ID_REUSED','request_id'); end if;
        return v_receipt.result;
    end if;
    if v_list.household_id is null or not v_list.categories_initialized then
        return woorisseum_private.shopping_failure('LIST_NOT_INITIALIZED'); end if;
    if not exists(select 1 from public.shopping_trips where household_id=p_household_id and id=p_trip_id) then
        return woorisseum_private.shopping_failure('TRIP_NOT_FOUND'); end if;
    select * into v_current from public.shopping_trip_titles where household_id=p_household_id and trip_id=p_trip_id;
    if coalesce(v_current.revision,0)<>p_expected_revision then return woorisseum_private.shopping_failure('VERSION_CONFLICT'); end if;
    v_changed:=woorisseum_private.open_field_v1(v_current.title_cipher,'shopping-trip:'||p_household_id||':'||p_trip_id||':title') is distinct from v_title;
    v_revision:=v_list.revision;
    if v_changed then
        if v_list.revision=9223372036854775807 or v_list.history_revision=9223372036854775807 then
            return woorisseum_private.shopping_failure('INVALID_ARGUMENT'); end if;
        insert into public.shopping_trip_titles(household_id,trip_id,title_cipher,revision)
            values(p_household_id,p_trip_id,woorisseum_private.seal_field_v1(v_title,'shopping-trip:'||p_household_id||':'||p_trip_id||':title'),p_expected_revision+1)
            on conflict(household_id,trip_id) do update set title_cipher=excluded.title_cipher,revision=excluded.revision;
        -- 기존 list revision 트리거가 realtime 갱신 신호도 발생시킨다.
        update public.shopping_lists set history_revision=history_revision+1 where household_id=p_household_id returning revision into v_revision;
    end if;
    v_result:=jsonb_build_object('ok',true,'error',null,'data',jsonb_build_object('household_id',p_household_id,
        'request_id',p_request_id,'operation','RENAME_TRIP','changed',v_changed,'list_revision',v_revision));
    insert into woorisseum_private.shopping_requests(user_id,request_id,household_id,operation,payload,result)
        values(v_user,p_request_id,p_household_id,'RENAME_TRIP',
            jsonb_build_object('_wse_v1',woorisseum_private.seal_field_v1(v_payload::text,v_context)),v_result);
    return v_result;
end;
$function$;
revoke all on function public.get_shared_shopping_trip_v1(uuid,uuid) from public,anon,authenticated;
revoke all on function public.rename_shared_shopping_trip_v1(uuid,uuid,uuid,text,bigint) from public,anon,authenticated;
grant execute on function public.get_shared_shopping_trip_v1(uuid,uuid) to authenticated;
grant execute on function public.rename_shared_shopping_trip_v1(uuid,uuid,uuid,text,bigint) to authenticated;
commit;

-- 2행 모두 authenticated=true / anon=false.
select p.proname as function_name,
    has_function_privilege('authenticated',p.oid,'EXECUTE') as authenticated_can_execute,
    has_function_privilege('anon',p.oid,'EXECUTE') as anon_can_execute
from pg_proc p join pg_namespace n on n.oid=p.pronamespace where n.nspname='public'
    and p.proname in ('get_shared_shopping_trip_v1','rename_shared_shopping_trip_v1') order by p.proname;
