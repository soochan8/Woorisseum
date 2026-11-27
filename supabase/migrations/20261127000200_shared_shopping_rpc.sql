-- 공용 장보기 2차: 일관된 목록 조회·초기화·물품·카테고리 쓰기 RPC.
-- 공용 장보기 1차 적용 후 SQL Editor Role=postgres에서 파일 전체를 한 번 실행한다.
-- 키·URL·사용자 ID를 넣지 않는다. 기존 스키마 파일을 다시 실행하지 않는다.
-- 앱·Room·Realtime publication·기존 사용자 데이터는 변경하지 않는다.
begin;
do $preflight$
begin
    if current_user <> 'postgres' then raise exception 'Run as postgres in Supabase SQL Editor'; end if;
    if to_regclass('public.shopping_items') is null or to_regclass('public.shopping_categories') is null
       or to_regclass('public.shopping_lists') is null
       or to_regprocedure('woorisseum_private.lock_users(uuid[])') is null
       or to_regprocedure('woorisseum_private.shopping_trim(text)') is null then
        raise exception 'Apply household migrations and shared_shopping_schema first';
    end if;
end;
$preflight$;

-- 성공한 명령의 원본 입력과 영수증. 앱은 이 테이블을 직접 읽거나 고치지 못한다.
-- 보존 기한 없이 유지한다. 임의 정리 후 오래된 작업을 재적용하지 않는다.
create table woorisseum_private.shopping_requests (
    user_id uuid not null references public.profiles(user_id) on delete restrict,
    request_id uuid not null,
    household_id uuid not null references public.households(id) on delete restrict,
    operation text not null check (operation in ('INITIALIZE','ADD_ITEM','UPDATE_ITEM','SET_PURCHASED',
        'DELETE_ITEM','ADD_CATEGORY','RENAME_CATEGORY','DELETE_CATEGORY','MOVE_CATEGORY')),
    payload jsonb not null,
    result jsonb not null check ((result->>'ok') is not distinct from 'true'),
    created_at timestamptz not null default clock_timestamp(),
    primary key (user_id, request_id)
);
alter table woorisseum_private.shopping_requests enable row level security;
revoke all on table woorisseum_private.shopping_requests from public, anon, authenticated;

create function woorisseum_private.shopping_failure(p_code text, p_field text default null, p_details jsonb default null)
returns jsonb language sql immutable set search_path = ''
as $function$
    select jsonb_build_object('ok',false,'data',null,
        'error',jsonb_build_object('code',p_code,'field',p_field,'details',p_details));
$function$;

create function woorisseum_private.shopping_item_json(p_row public.shopping_items)
returns jsonb language sql immutable strict set search_path = ''
as $function$
    select to_jsonb(p_row);
$function$;
create function woorisseum_private.shopping_category_json(p_row public.shopping_categories)
returns jsonb language sql immutable strict set search_path = ''
as $function$
    select to_jsonb(p_row) - 'name_key';
$function$;

-- STABLE 함수의 단일 SELECT로 구성원·목록·분류·물품을 같은 스냅샷에서 읽는다.
create function public.get_shared_shopping_list_v1(p_household_id uuid)
returns jsonb language plpgsql stable security definer set search_path = ''
as $function$
declare v_result jsonb;
begin
    if auth.uid() is null then raise exception using errcode='42501',message='Authentication required'; end if;
    if p_household_id is null then return woorisseum_private.shopping_failure('INVALID_ARGUMENT','household_id'); end if;
    select jsonb_build_object('ok',true,'error',null,'data',jsonb_build_object(
        'household_id',h.id,'revision',coalesce(l.revision,0),'categories_initialized',coalesce(l.categories_initialized,false),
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

-- 실제 명령 로직은 하나의 장보기 트랜잭션 경계에서만 호출한다.
-- 이 내부 함수는 앱에 공개하지 않는다. 공개 래퍼는 아래에서 타입이 있는 인자를 받는다.
create function woorisseum_private.shopping_command(p_household_id uuid,p_request_id uuid,p_operation text,p_input jsonb)
returns jsonb language plpgsql volatile set search_path = ''
as $function$
declare
    v_user uuid := auth.uid();
    v_home uuid;
    v_receipt woorisseum_private.shopping_requests%rowtype;
    v_list public.shopping_lists%rowtype;
    v_item public.shopping_items%rowtype;
    v_category public.shopping_categories%rowtype;
    v_name text; v_quantity text; v_memo text; v_id uuid; v_category_id uuid; v_before uuid;
    v_expected bigint; v_count bigint; v_position bigint; v_rows bigint; v_revision bigint;
    v_purchased boolean; v_changed boolean := false;
    v_names text[]; v_order uuid[]; v_index integer;
    v_data jsonb := '{}'::jsonb; v_result jsonb;
begin
    if v_user is null or not exists(select 1 from auth.users where id=v_user) then
        raise exception using errcode='42501',message='Authentication required';
    end if;
    if p_household_id is null or p_request_id is null then
        return woorisseum_private.shopping_failure('INVALID_ARGUMENT','household_id_or_request_id');
    end if;
    -- 요청에 저장된 공간을 검증한다. 오래된 outbox를 새 공간에 자동 재적용하지 않는다.
    perform woorisseum_private.lock_users(array[v_user]);
    select household_id into v_home from public.household_members where user_id=v_user;
    if v_home is distinct from p_household_id then return woorisseum_private.shopping_failure('HOUSEHOLD_UNAVAILABLE'); end if;
    perform id from public.households where id=p_household_id and closed_at is null for update;
    if not found then return woorisseum_private.shopping_failure('HOUSEHOLD_UNAVAILABLE'); end if;
    if not exists(select 1 from public.household_members where user_id=v_user and household_id=p_household_id) then
        return woorisseum_private.shopping_failure('HOUSEHOLD_UNAVAILABLE');
    end if;
    -- 사용자 → 공간 → 목록 → 업무 행 순서. 공간 잠금은 최초 목록 생성도 직렬화한다.
    select * into v_list from public.shopping_lists where household_id=p_household_id for update;
    select * into v_receipt from woorisseum_private.shopping_requests where user_id=v_user and request_id=p_request_id;
    if found then
        if v_receipt.household_id is distinct from p_household_id or v_receipt.operation is distinct from p_operation
           or v_receipt.payload is distinct from p_input then
            return woorisseum_private.shopping_failure('REQUEST_ID_REUSED','request_id');
        end if;
        return v_receipt.result; -- 다시 실행하지 않는다. 오래된 영수증은 최신 목록 스냅샷이 아니다.
    end if;
    if p_operation is null or p_operation not in ('INITIALIZE','ADD_ITEM','UPDATE_ITEM','SET_PURCHASED',
       'DELETE_ITEM','ADD_CATEGORY','RENAME_CATEGORY','DELETE_CATEGORY','MOVE_CATEGORY') then
        return woorisseum_private.shopping_failure('INVALID_ARGUMENT','operation');
    end if;
    if p_operation <> 'INITIALIZE' and (v_list.household_id is null or not v_list.categories_initialized) then
        return woorisseum_private.shopping_failure('LIST_NOT_INITIALIZED');
    end if;

    if p_operation = 'INITIALIZE' then
        if jsonb_typeof(p_input->'names') is distinct from 'array' then
            return woorisseum_private.shopping_failure('INVALID_ARGUMENT','category_names');
        end if;
        -- 초기화 요청의 최대 100개는 요청 크기 제한이며, 사용자 분류 총 개수 제한이 아니다.
        if jsonb_array_length(p_input->'names') > 100 or exists(
            select 1 from jsonb_array_elements(p_input->'names') n where jsonb_typeof(n) <> 'string') then
            return woorisseum_private.shopping_failure('INVALID_ARGUMENT','category_names');
        end if;
        select coalesce(array_agg(woorisseum_private.shopping_trim(n.value) order by n.ordinality),'{}'::text[])
        into v_names from jsonb_array_elements_text(p_input->'names') with ordinality n(value,ordinality);
        if exists(select 1 from unnest(v_names) n where char_length(n) not between 1 and 100 or n in ('전체','미분류')) then
            return woorisseum_private.shopping_failure('INVALID_ARGUMENT','category_names');
        end if;
        if cardinality(v_names) <> (select count(distinct lower(n)) from unnest(v_names) n) then
            return woorisseum_private.shopping_failure('DUPLICATE_NAME','category_names');
        end if;
        if v_list.categories_initialized then
            v_changed := false; -- 최초 초기화 이후에는 삭제한 기본 분류도 다시 생성하지 않는다.
        else
            if exists(select 1 from public.shopping_categories where household_id=p_household_id)
               or exists(select 1 from public.shopping_items where household_id=p_household_id) then
                return woorisseum_private.shopping_failure('INITIALIZATION_CONFLICT');
            end if;
            if v_list.household_id is null then
                insert into public.shopping_lists(household_id,created_by,updated_by) values(p_household_id,v_user,v_user);
            end if;
            insert into public.shopping_categories(household_id,name,position,created_by,updated_by)
                select p_household_id,n.value,n.ordinality-1,v_user,v_user from unnest(v_names) with ordinality n(value,ordinality);
            v_changed := true;
        end if;
    elsif p_operation in ('ADD_ITEM','UPDATE_ITEM') then
        v_id := (p_input->>'id')::uuid;
        v_name := woorisseum_private.shopping_trim(p_input->>'name');
        v_quantity := nullif(woorisseum_private.shopping_trim(p_input->>'quantity'),'');
        v_memo := nullif(woorisseum_private.shopping_trim(p_input->>'memo'),'');
        v_category_id := (p_input->>'category_id')::uuid;
        if v_id is null or v_name is null or char_length(v_name) not between 1 and 100
           or char_length(v_quantity)>100 or char_length(v_memo)>100 then
            return woorisseum_private.shopping_failure('INVALID_ARGUMENT','item');
        end if;
        if v_category_id is not null and not exists(select 1 from public.shopping_categories
            where household_id=p_household_id and id=v_category_id and deleted_at is null) then
            return woorisseum_private.shopping_failure('CATEGORY_NOT_FOUND','category_id');
        end if;
        select * into v_item from public.shopping_items where household_id=p_household_id and id=v_id for update;
        if p_operation='ADD_ITEM' then
            if v_item.id is not null then return woorisseum_private.shopping_failure('ID_ALREADY_EXISTS','id'); end if;
        else
            v_expected := (p_input->>'expected_revision')::bigint;
            if v_expected is null or v_expected<1 then return woorisseum_private.shopping_failure('INVALID_ARGUMENT','expected_revision'); end if;
            if v_item.id is null or v_item.deleted_at is not null then return woorisseum_private.shopping_failure('ITEM_NOT_FOUND'); end if;
            if v_item.content_revision<>v_expected then return woorisseum_private.shopping_failure('VERSION_CONFLICT','content_revision'); end if;
        end if;
        if exists(select 1 from public.shopping_items where household_id=p_household_id and deleted_at is null and name=v_name collate "C" and id<>v_id) then
            return woorisseum_private.shopping_failure('DUPLICATE_NAME','name');
        end if;
        if p_operation='ADD_ITEM' then
            insert into public.shopping_items(household_id,id,name,quantity,memo,category_id,created_by,updated_by)
                values(p_household_id,v_id,v_name,v_quantity,v_memo,v_category_id,v_user,v_user) returning * into v_item;
            v_changed := true;
        elsif row(v_item.name,v_item.quantity,v_item.memo,v_item.category_id) is distinct from row(v_name,v_quantity,v_memo,v_category_id) then
            update public.shopping_items set name=v_name,quantity=v_quantity,memo=v_memo,category_id=v_category_id
                where household_id=p_household_id and id=v_id and deleted_at is null and content_revision=v_expected returning * into v_item;
            if not found then raise exception 'Shopping content update lost its lock'; end if;
            v_changed := true;
        end if;
        v_data := jsonb_build_object('item',woorisseum_private.shopping_item_json(v_item));
    elsif p_operation='SET_PURCHASED' then
        v_id := (p_input->>'id')::uuid; v_expected := (p_input->>'expected_revision')::bigint;
        v_purchased := (p_input->>'purchased')::boolean;
        if v_id is null or v_expected is null or v_expected<1 or v_purchased is null then
            return woorisseum_private.shopping_failure('INVALID_ARGUMENT','purchase');
        end if;
        select * into v_item from public.shopping_items where household_id=p_household_id and id=v_id for update;
        if v_item.id is null or v_item.deleted_at is not null then return woorisseum_private.shopping_failure('ITEM_NOT_FOUND'); end if;
        if v_item.purchase_revision<>v_expected then return woorisseum_private.shopping_failure('VERSION_CONFLICT','purchase_revision'); end if;
        if v_item.purchased is distinct from v_purchased then
            update public.shopping_items set purchased=v_purchased where household_id=p_household_id and id=v_id
                and deleted_at is null and purchase_revision=v_expected returning * into v_item;
            if not found then raise exception 'Shopping purchase update lost its lock'; end if;
            v_changed := true;
        end if;
        v_data := jsonb_build_object('item',woorisseum_private.shopping_item_json(v_item));
    elsif p_operation='DELETE_ITEM' then
        v_id := (p_input->>'id')::uuid; v_expected := (p_input->>'expected_revision')::bigint;
        if v_id is null or v_expected is null or v_expected<1 then return woorisseum_private.shopping_failure('INVALID_ARGUMENT','item'); end if;
        select * into v_item from public.shopping_items where household_id=p_household_id and id=v_id for update;
        if v_item.id is not null and v_item.deleted_at is null then
            if v_item.revision<>v_expected then return woorisseum_private.shopping_failure('VERSION_CONFLICT','revision'); end if;
            update public.shopping_items set deleted_at=clock_timestamp() where household_id=p_household_id and id=v_id
                and deleted_at is null and revision=v_expected;
            if not found then raise exception 'Shopping delete lost its lock'; end if;
            v_changed := true;
        end if;
        v_data := jsonb_build_object('id',v_id);
    elsif p_operation in ('ADD_CATEGORY','RENAME_CATEGORY') then
        v_id := (p_input->>'id')::uuid; v_name := woorisseum_private.shopping_trim(p_input->>'name');
        if v_id is null or v_name is null or char_length(v_name) not between 1 and 100 then
            return woorisseum_private.shopping_failure('INVALID_ARGUMENT','category');
        end if;
        if v_name in ('전체','미분류') then return woorisseum_private.shopping_failure('RESERVED_NAME','name'); end if;
        select * into v_category from public.shopping_categories where household_id=p_household_id and id=v_id for update;
        if p_operation='ADD_CATEGORY' then
            if v_category.id is not null then return woorisseum_private.shopping_failure('ID_ALREADY_EXISTS','id'); end if;
        else
            v_expected := (p_input->>'expected_revision')::bigint;
            if v_expected is null or v_expected<1 then return woorisseum_private.shopping_failure('INVALID_ARGUMENT','expected_revision'); end if;
            if v_category.id is null or v_category.deleted_at is not null then return woorisseum_private.shopping_failure('CATEGORY_NOT_FOUND'); end if;
            if v_category.content_revision<>v_expected then return woorisseum_private.shopping_failure('VERSION_CONFLICT','content_revision'); end if;
        end if;
        if exists(select 1 from public.shopping_categories where household_id=p_household_id and deleted_at is null and name_key=lower(v_name) collate "C" and id<>v_id) then
            return woorisseum_private.shopping_failure('DUPLICATE_NAME','name');
        end if;
        if p_operation='ADD_CATEGORY' then
            select coalesce(max(position)+1,0) into v_position from public.shopping_categories where household_id=p_household_id and deleted_at is null;
            insert into public.shopping_categories(household_id,id,name,position,created_by,updated_by)
                values(p_household_id,v_id,v_name,v_position,v_user,v_user) returning * into v_category;
            v_changed := true;
        elsif v_category.name is distinct from v_name then
            update public.shopping_categories set name=v_name where household_id=p_household_id and id=v_id and deleted_at is null
                and content_revision=v_expected returning * into v_category;
            if not found then raise exception 'Shopping category rename lost its lock'; end if;
            v_changed := true;
        end if;
        v_data := jsonb_build_object('category',woorisseum_private.shopping_category_json(v_category));
    elsif p_operation='DELETE_CATEGORY' then
        v_id := (p_input->>'id')::uuid; v_expected := (p_input->>'expected_revision')::bigint;
        v_count := (p_input->>'expected_item_count')::bigint;
        if v_id is null or v_expected is null or v_expected<1 or v_count is null or v_count<0 then
            return woorisseum_private.shopping_failure('INVALID_ARGUMENT','category');
        end if;
        select * into v_category from public.shopping_categories where household_id=p_household_id and id=v_id for update;
        if v_category.id is not null and v_category.deleted_at is null then
            if v_category.content_revision<>v_expected then return woorisseum_private.shopping_failure('VERSION_CONFLICT','content_revision'); end if;
            select count(*) into v_rows from public.shopping_items where household_id=p_household_id and category_id=v_id and deleted_at is null;
            if v_rows<>v_count then return woorisseum_private.shopping_failure('CATEGORY_USAGE_CHANGED','expected_item_count',jsonb_build_object('current_item_count',v_rows)); end if;
            update public.shopping_items set category_id=null where household_id=p_household_id and category_id=v_id and deleted_at is null;
            update public.shopping_categories set deleted_at=clock_timestamp() where household_id=p_household_id and id=v_id and deleted_at is null;
            with ranked as (select id,row_number() over(order by position,id)-1 pos from public.shopping_categories
                where household_id=p_household_id and deleted_at is null)
            update public.shopping_categories c set position=r.pos from ranked r
                where c.household_id=p_household_id and c.id=r.id and c.position is distinct from r.pos;
            v_changed := true;
        else v_count := 0;
        end if;
        v_data := jsonb_build_object('id',v_id,'affected_item_count',v_count);
    elsif p_operation='MOVE_CATEGORY' then
        v_id := (p_input->>'id')::uuid; v_before := (p_input->>'before_id')::uuid;
        if v_id is null then return woorisseum_private.shopping_failure('INVALID_ARGUMENT','id'); end if;
        select array_agg(id order by position,id) into v_order from public.shopping_categories where household_id=p_household_id and deleted_at is null;
        if array_position(v_order,v_id) is null then return woorisseum_private.shopping_failure('CATEGORY_NOT_FOUND','id'); end if;
        if v_before is not null and array_position(v_order,v_before) is null then return woorisseum_private.shopping_failure('CATEGORY_NOT_FOUND','before_id'); end if;
        if v_id is distinct from v_before then
            v_order := array_remove(v_order,v_id);
            if v_before is null then v_order := v_order || v_id;
            else
                v_index := array_position(v_order,v_before);
                v_order := coalesce(v_order[1:v_index-1],'{}'::uuid[]) || v_id || coalesce(v_order[v_index:cardinality(v_order)],'{}'::uuid[]);
            end if;
            update public.shopping_categories c set position=r.pos-1 from unnest(v_order) with ordinality r(id,pos)
                where c.household_id=p_household_id and c.id=r.id and c.deleted_at is null and c.position is distinct from r.pos-1;
            get diagnostics v_rows = row_count;
            v_changed := v_rows>0;
        end if;
        v_data := jsonb_build_object('id',v_id);
    end if;

    if v_changed then
        update public.shopping_lists set categories_initialized=categories_initialized or p_operation='INITIALIZE'
            where household_id=p_household_id returning revision into v_revision;
        if not found then raise exception 'Shopping list disappeared during mutation'; end if;
    else select revision into v_revision from public.shopping_lists where household_id=p_household_id;
    end if;
    v_result := jsonb_build_object('ok',true,'error',null,'data',v_data || jsonb_build_object(
        'household_id',p_household_id,'request_id',p_request_id,'operation',p_operation,'changed',v_changed,'list_revision',v_revision));
    insert into woorisseum_private.shopping_requests(user_id,request_id,household_id,operation,payload,result)
        values(v_user,p_request_id,p_household_id,p_operation,p_input,v_result);
    return v_result;
    -- 예상하지 못한 오류는 잡아서 성공/업무 실패로 바꾸지 않는다. 변경·목록 버전·영수증이 함께 롤백된다.
end;
$function$;

create function public.initialize_shared_shopping_v1(p_household_id uuid,p_request_id uuid,p_category_names text[])
returns jsonb language sql volatile security definer set search_path = ''
as $function$
    select woorisseum_private.shopping_command(p_household_id,p_request_id,'INITIALIZE',jsonb_build_object('names',p_category_names));
$function$;

create function public.add_shared_shopping_item_v1(p_household_id uuid,p_request_id uuid,p_item_id uuid,p_name text,p_quantity text,p_memo text,p_category_id uuid)
returns jsonb language sql volatile security definer set search_path = ''
as $function$
    select woorisseum_private.shopping_command(p_household_id,p_request_id,'ADD_ITEM',jsonb_build_object('id',p_item_id,'name',p_name,'quantity',p_quantity,'memo',p_memo,'category_id',p_category_id));
$function$;

create function public.update_shared_shopping_item_v1(p_household_id uuid,p_request_id uuid,p_item_id uuid,p_name text,p_quantity text,p_memo text,p_category_id uuid,p_expected_content_revision bigint)
returns jsonb language sql volatile security definer set search_path = ''
as $function$
    select woorisseum_private.shopping_command(p_household_id,p_request_id,'UPDATE_ITEM',jsonb_build_object('id',p_item_id,'name',p_name,'quantity',p_quantity,'memo',p_memo,'category_id',p_category_id,'expected_revision',p_expected_content_revision));
$function$;

create function public.set_shared_shopping_purchased_v1(p_household_id uuid,p_request_id uuid,p_item_id uuid,p_purchased boolean,p_expected_purchase_revision bigint)
returns jsonb language sql volatile security definer set search_path = ''
as $function$
    select woorisseum_private.shopping_command(p_household_id,p_request_id,'SET_PURCHASED',jsonb_build_object('id',p_item_id,'purchased',p_purchased,'expected_revision',p_expected_purchase_revision));
$function$;

create function public.delete_shared_shopping_item_v1(p_household_id uuid,p_request_id uuid,p_item_id uuid,p_expected_revision bigint)
returns jsonb language sql volatile security definer set search_path = ''
as $function$
    select woorisseum_private.shopping_command(p_household_id,p_request_id,'DELETE_ITEM',jsonb_build_object('id',p_item_id,'expected_revision',p_expected_revision));
$function$;

create function public.add_shared_shopping_category_v1(p_household_id uuid,p_request_id uuid,p_category_id uuid,p_name text)
returns jsonb language sql volatile security definer set search_path = ''
as $function$
    select woorisseum_private.shopping_command(p_household_id,p_request_id,'ADD_CATEGORY',jsonb_build_object('id',p_category_id,'name',p_name));
$function$;

create function public.rename_shared_shopping_category_v1(p_household_id uuid,p_request_id uuid,p_category_id uuid,p_name text,p_expected_content_revision bigint)
returns jsonb language sql volatile security definer set search_path = ''
as $function$
    select woorisseum_private.shopping_command(p_household_id,p_request_id,'RENAME_CATEGORY',jsonb_build_object('id',p_category_id,'name',p_name,'expected_revision',p_expected_content_revision));
$function$;

create function public.delete_shared_shopping_category_v1(p_household_id uuid,p_request_id uuid,p_category_id uuid,p_expected_content_revision bigint,p_expected_item_count bigint)
returns jsonb language sql volatile security definer set search_path = ''
as $function$
    select woorisseum_private.shopping_command(p_household_id,p_request_id,'DELETE_CATEGORY',jsonb_build_object('id',p_category_id,'expected_revision',p_expected_content_revision,'expected_item_count',p_expected_item_count));
$function$;

create function public.move_shared_shopping_category_v1(p_household_id uuid,p_request_id uuid,p_category_id uuid,p_before_category_id uuid)
returns jsonb language sql volatile security definer set search_path = ''
as $function$
    select woorisseum_private.shopping_command(p_household_id,p_request_id,'MOVE_CATEGORY',jsonb_build_object('id',p_category_id,'before_id',p_before_category_id));
$function$;

-- 기본 함수 권한에 의존하지 않고 공개 역할을 명시적으로 제한한다.
revoke all on function public.get_shared_shopping_list_v1(uuid) from public, anon, authenticated;
grant execute on function public.get_shared_shopping_list_v1(uuid) to authenticated;
revoke all on function public.initialize_shared_shopping_v1(uuid,uuid,text[]) from public, anon, authenticated;
grant execute on function public.initialize_shared_shopping_v1(uuid,uuid,text[]) to authenticated;
revoke all on function public.add_shared_shopping_item_v1(uuid,uuid,uuid,text,text,text,uuid) from public, anon, authenticated;
grant execute on function public.add_shared_shopping_item_v1(uuid,uuid,uuid,text,text,text,uuid) to authenticated;
revoke all on function public.update_shared_shopping_item_v1(uuid,uuid,uuid,text,text,text,uuid,bigint) from public, anon, authenticated;
grant execute on function public.update_shared_shopping_item_v1(uuid,uuid,uuid,text,text,text,uuid,bigint) to authenticated;
revoke all on function public.set_shared_shopping_purchased_v1(uuid,uuid,uuid,boolean,bigint) from public, anon, authenticated;
grant execute on function public.set_shared_shopping_purchased_v1(uuid,uuid,uuid,boolean,bigint) to authenticated;
revoke all on function public.delete_shared_shopping_item_v1(uuid,uuid,uuid,bigint) from public, anon, authenticated;
grant execute on function public.delete_shared_shopping_item_v1(uuid,uuid,uuid,bigint) to authenticated;
revoke all on function public.add_shared_shopping_category_v1(uuid,uuid,uuid,text) from public, anon, authenticated;
grant execute on function public.add_shared_shopping_category_v1(uuid,uuid,uuid,text) to authenticated;
revoke all on function public.rename_shared_shopping_category_v1(uuid,uuid,uuid,text,bigint) from public, anon, authenticated;
grant execute on function public.rename_shared_shopping_category_v1(uuid,uuid,uuid,text,bigint) to authenticated;
revoke all on function public.delete_shared_shopping_category_v1(uuid,uuid,uuid,bigint,bigint) from public, anon, authenticated;
grant execute on function public.delete_shared_shopping_category_v1(uuid,uuid,uuid,bigint,bigint) to authenticated;
revoke all on function public.move_shared_shopping_category_v1(uuid,uuid,uuid,uuid) from public, anon, authenticated;
grant execute on function public.move_shared_shopping_category_v1(uuid,uuid,uuid,uuid) to authenticated;
revoke all on function woorisseum_private.shopping_failure(text,text,jsonb) from public, anon, authenticated;
revoke all on function woorisseum_private.shopping_item_json(public.shopping_items) from public, anon, authenticated;
revoke all on function woorisseum_private.shopping_category_json(public.shopping_categories) from public, anon, authenticated;
revoke all on function woorisseum_private.shopping_command(uuid,uuid,text,jsonb) from public, anon, authenticated;

commit;

-- 10행 모두 authenticated=true / anon=false여야 한다.
select p.proname as function_name,
    has_function_privilege('authenticated',p.oid,'EXECUTE') as authenticated_can_execute,
    has_function_privilege('anon',p.oid,'EXECUTE') as anon_can_execute
from pg_catalog.pg_proc p join pg_catalog.pg_namespace n on n.oid=p.pronamespace
where n.nspname='public' and p.proname in (
    'get_shared_shopping_list_v1','initialize_shared_shopping_v1','add_shared_shopping_item_v1',
    'update_shared_shopping_item_v1','set_shared_shopping_purchased_v1','delete_shared_shopping_item_v1',
    'add_shared_shopping_category_v1','rename_shared_shopping_category_v1',
    'delete_shared_shopping_category_v1','move_shared_shopping_category_v1')
order by p.proname;
