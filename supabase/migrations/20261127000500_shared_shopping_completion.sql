-- 공용 장보기 5차: 완료 기록·원자적 마치기·기록 페이지 조회.
-- SQL Editor 새 Query / Role=postgres에서 전체 실행. 기존 사용자 기록을 삭제하지 않는다.
begin;
do $preflight$
begin
    if current_user <> 'postgres' then raise exception 'Run as postgres'; end if;
    if to_regclass('woorisseum_private.shopping_requests') is null
       or to_regprocedure('public.get_shared_shopping_list_v1(uuid)') is null then
        raise exception 'Apply shared shopping schema and RPC migrations first';
    end if;
end;
$preflight$;

create table public.shopping_trips (
    household_id uuid not null references public.households(id) on delete restrict,
    id uuid not null default gen_random_uuid(),
    completed_at timestamptz not null default clock_timestamp(),
    completed_by uuid not null references public.profiles(user_id) on delete restrict,
    primary key (household_id,id)
);
create index shopping_trips_page on public.shopping_trips(household_id,completed_at desc,id desc);
create table public.shopping_trip_items (
    household_id uuid not null,
    trip_id uuid not null,
    id uuid not null,
    position bigint not null check (position>=0),
    name text not null check (char_length(name) between 1 and 100),
    quantity text check (char_length(quantity) between 1 and 100),
    memo text check (char_length(memo) between 1 and 100),
    category_id uuid,
    category_name text check (char_length(category_name) between 1 and 100),
    primary key (household_id,trip_id,id),
    unique (household_id,id),
    foreign key (household_id,trip_id) references public.shopping_trips(household_id,id) on delete restrict,
    check ((category_id is null) = (category_name is null))
);
create index shopping_trip_items_order on public.shopping_trip_items(household_id,trip_id,position,id);
alter table public.shopping_trips enable row level security;
alter table public.shopping_trip_items enable row level security;
revoke all on public.shopping_trips,public.shopping_trip_items from public,anon,authenticated;
grant select on public.shopping_trips,public.shopping_trip_items to authenticated;
create policy shopping_trips_read on public.shopping_trips for select to authenticated
    using (household_id=(select woorisseum_private.current_household_id()));
create policy shopping_trip_items_read on public.shopping_trip_items for select to authenticated
    using (household_id=(select woorisseum_private.current_household_id()));

-- 과거 이름·분류를 현재 항목과 독립적으로 보존한다.
create function woorisseum_private.reject_shopping_history_change()
returns trigger language plpgsql set search_path=''
as $function$ begin raise exception 'Shopping completion history is immutable'; end; $function$;
revoke all on function woorisseum_private.reject_shopping_history_change() from public,anon,authenticated;
create trigger shopping_trips_immutable before update or delete on public.shopping_trips
    for each row execute function woorisseum_private.reject_shopping_history_change();
create trigger shopping_trip_items_immutable before update or delete on public.shopping_trip_items
    for each row execute function woorisseum_private.reject_shopping_history_change();

alter table woorisseum_private.shopping_requests drop constraint shopping_requests_operation_check;
alter table woorisseum_private.shopping_requests add constraint shopping_requests_operation_check
    check (operation in ('INITIALIZE','ADD_ITEM','UPDATE_ITEM','SET_PURCHASED','DELETE_ITEM',
        'ADD_CATEGORY','RENAME_CATEGORY','DELETE_CATEGORY','MOVE_CATEGORY','FINISH'));

create function public.finish_shared_shopping_v1(p_household_id uuid,p_request_id uuid,p_item_ids uuid[])
returns jsonb language plpgsql volatile security definer set search_path=''
as $function$
declare
    v_user uuid:=auth.uid(); v_home uuid; v_trip uuid; v_revision bigint; v_count bigint; v_rows bigint;
    v_receipt woorisseum_private.shopping_requests%rowtype;
    v_list public.shopping_lists%rowtype;
    v_payload jsonb:=jsonb_build_object('item_ids',p_item_ids); v_result jsonb;
begin
    if v_user is null or not exists(select 1 from auth.users where id=v_user) then
        raise exception using errcode='42501',message='Authentication required';
    end if;
    if p_household_id is null or p_request_id is null or p_item_ids is null
       or cardinality(p_item_ids)=0 or array_ndims(p_item_ids)<>1
       or array_position(p_item_ids,null) is not null
       or cardinality(p_item_ids)<>(select count(distinct id) from unnest(p_item_ids) id) then
        return woorisseum_private.shopping_failure('INVALID_ARGUMENT','item_ids');
    end if;
    -- 기존 명령과 같은 잠금 순서로 경합·초기화·재전송을 직렬화한다.
    perform woorisseum_private.lock_users(array[v_user]);
    select household_id into v_home from public.household_members where user_id=v_user;
    if v_home is distinct from p_household_id then return woorisseum_private.shopping_failure('HOUSEHOLD_UNAVAILABLE'); end if;
    perform id from public.households where id=p_household_id and closed_at is null for update;
    if not found or not exists(select 1 from public.household_members where user_id=v_user and household_id=p_household_id) then
        return woorisseum_private.shopping_failure('HOUSEHOLD_UNAVAILABLE');
    end if;
    select * into v_list from public.shopping_lists where household_id=p_household_id for update;
    select * into v_receipt from woorisseum_private.shopping_requests where user_id=v_user and request_id=p_request_id;
    if found then
        if v_receipt.household_id is distinct from p_household_id or v_receipt.operation<>'FINISH'
           or v_receipt.payload is distinct from v_payload then
            return woorisseum_private.shopping_failure('REQUEST_ID_REUSED','request_id');
        end if;
        return v_receipt.result;
    end if;
    if v_list.household_id is null or not v_list.categories_initialized then
        return woorisseum_private.shopping_failure('LIST_NOT_INITIALIZED');
    end if;
    perform id from public.shopping_items where household_id=p_household_id and id=any(p_item_ids)
        and purchased and deleted_at is null order by id for update;
    if not found then return woorisseum_private.shopping_failure('NOTHING_TO_FINISH'); end if;
    insert into public.shopping_trips(household_id,completed_by) values(p_household_id,v_user) returning id into v_trip;
    insert into public.shopping_trip_items(household_id,trip_id,id,position,name,quantity,memo,category_id,category_name)
        select i.household_id,v_trip,i.id,row_number() over(order by i.created_at,i.id)-1,
            i.name,i.quantity,i.memo,i.category_id,c.name
        from public.shopping_items i left join public.shopping_categories c
            on c.household_id=i.household_id and c.id=i.category_id and c.deleted_at is null
        where i.household_id=p_household_id and i.id=any(p_item_ids) and i.purchased and i.deleted_at is null;
    get diagnostics v_count=row_count;
    if v_count=0 then raise exception 'Completion snapshot must not be empty'; end if;
    update public.shopping_items i set deleted_at=clock_timestamp()
        where i.household_id=p_household_id and i.deleted_at is null and i.purchased
          and exists(select 1 from public.shopping_trip_items s where s.household_id=i.household_id and s.trip_id=v_trip and s.id=i.id);
    get diagnostics v_rows=row_count;
    if v_rows<>v_count then raise exception 'Completion snapshot/removal mismatch'; end if;
    update public.shopping_lists set categories_initialized=categories_initialized
        where household_id=p_household_id returning revision into v_revision;
    v_result:=jsonb_build_object('ok',true,'error',null,'data',jsonb_build_object(
        'household_id',p_household_id,'request_id',p_request_id,'operation','FINISH','changed',true,
        'list_revision',v_revision,'trip_id',v_trip,'completed_count',v_count));
    insert into woorisseum_private.shopping_requests(user_id,request_id,household_id,operation,payload,result)
        values(v_user,p_request_id,p_household_id,'FINISH',v_payload,v_result);
    return v_result;
end;
$function$;

create function public.get_shared_shopping_history_v1(p_household_id uuid,p_before_at timestamptz default null,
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
        'trips',coalesce((select jsonb_agg(jsonb_build_object('id',t.id,'completed_at',t.completed_at,
            'items',coalesce((select jsonb_agg(to_jsonb(i) order by i.position,i.id) from public.shopping_trip_items i
                where i.household_id=h.id and i.trip_id=t.id),'[]'::jsonb)) order by t.completed_at desc,t.id desc)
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
        'completion_available',true,'trip_count',(select count(*) from public.shopping_trips where household_id=h.id),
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

revoke all on function public.finish_shared_shopping_v1(uuid,uuid,uuid[]) from public,anon,authenticated;
grant execute on function public.finish_shared_shopping_v1(uuid,uuid,uuid[]) to authenticated;
revoke all on function public.get_shared_shopping_history_v1(uuid,timestamptz,uuid,integer) from public,anon,authenticated;
grant execute on function public.get_shared_shopping_history_v1(uuid,timestamptz,uuid,integer) to authenticated;
commit;

-- 2행 모두 authenticated=true / anon=false여야 한다.
select p.proname as function_name,
    has_function_privilege('authenticated',p.oid,'EXECUTE') as authenticated_can_execute,
    has_function_privilege('anon',p.oid,'EXECUTE') as anon_can_execute
from pg_proc p join pg_namespace n on n.oid=p.pronamespace where n.nspname='public'
    and p.proname in ('finish_shared_shopping_v1','get_shared_shopping_history_v1') order by p.proname;
