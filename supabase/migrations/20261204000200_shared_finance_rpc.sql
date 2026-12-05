-- 공동 지출·카드 2차. 1차 schema 적용 후 Role=postgres에서 전체 실행.
-- 쓰기는 요청 ID와 revision으로 보호한다. 개인 자료 가져오기는 명시적 IMPORT에서만 실행한다.
begin;
do $preflight$
begin
    if current_user <> 'postgres' then raise exception 'Run as postgres'; end if;
    if to_regclass('public.shared_expenses') is null then raise exception 'Apply finance schema first'; end if;
end;
$preflight$;

create function woorisseum_private.finance_failure(p_code text)
returns jsonb language sql immutable set search_path = '' as $fn$
    select jsonb_build_object('ok',false,'error',p_code);
$fn$;
create function woorisseum_private.finance_person(p_household uuid,p_id text)
returns jsonb language sql stable set search_path = '' as $fn$
    select jsonb_build_object('user_id',p.user_id::text,'name',p.display_name,'emoji',p.emoji_code)
    from public.profiles p join public.household_members m on m.user_id=p.user_id
    where m.household_id=p_household and p.user_id::text=p_id;
$fn$;
create function woorisseum_private.finance_card_json(p public.shared_cards)
returns jsonb language sql immutable set search_path = '' as $fn$
    select jsonb_build_object('id',p.id,'alias',p.alias,'issuer',p.issuer,'owner',p.owner_snapshot,
        'kind',p.kind,'revision',p.revision::text,'deleted',p.deleted_at is not null);
$fn$;
create function woorisseum_private.finance_expense_json(p public.shared_expenses)
returns jsonb language sql immutable set search_path = '' as $fn$
    select jsonb_build_object('id',p.id,'amount',p.amount::text,'date',p.spent_on::text,
        'merchant',p.merchant,'memo',p.memo,'category',p.category,'payment_type',p.payment_type,
        'card_id',p.card_id,'card',p.card_snapshot,'spender',p.spender_snapshot,
        'revision',p.revision::text,'deleted',p.deleted_at is not null);
$fn$;

-- 페이지는 ID순 100건. 모든 페이지를 동일 버전으로 받은 뒤에만 앱 캐시를 확정한다.
-- 첫 페이지 이후 expected_revision은 필수다. 삭제 행도 반환하며 조회 중에는 기존 캐시를 유지한다.
create function public.get_shared_finance_page_v1(
    p_household_id uuid,p_entity text,p_after_id uuid default null,p_expected_revision bigint default null)
returns jsonb language plpgsql volatile security definer set search_path = '' as $fn$
declare
    v_user uuid := auth.uid(); v_revision bigint; v_rows jsonb; v_next uuid; v_more boolean;
begin
    if v_user is null then raise exception using errcode='42501',message='Authentication required'; end if;
    perform woorisseum_private.lock_users(array[v_user]);
    perform id from public.households where id=p_household_id and closed_at is null for share;
    if not found or not exists(select 1 from public.household_members where household_id=p_household_id and user_id=v_user)
        or (select count(*) from public.household_members where household_id=p_household_id) <> 2 then
        return woorisseum_private.finance_failure('HOUSEHOLD_UNAVAILABLE');
    end if;
    if p_entity is null or p_entity not in ('CARD','EXPENSE')
       or (p_after_id is not null and p_expected_revision is null) then
        return woorisseum_private.finance_failure('INVALID_ARGUMENT');
    end if;
    insert into public.finance_workspaces(household_id) values(p_household_id) on conflict do nothing;
    select revision into v_revision from public.finance_workspaces where household_id=p_household_id;
    if p_expected_revision is not null and p_expected_revision <> v_revision then
        return woorisseum_private.finance_failure('STALE_SNAPSHOT');
    end if;
    if p_entity='CARD' then
        select coalesce(jsonb_agg(woorisseum_private.finance_card_json(x) order by x.id),'[]'::jsonb)
            into v_rows from (select * from public.shared_cards where household_id=p_household_id
                and (p_after_id is null or id>p_after_id) order by id limit 100) x;
    else
        select coalesce(jsonb_agg(woorisseum_private.finance_expense_json(x) order by x.id),'[]'::jsonb)
            into v_rows from (select * from public.shared_expenses where household_id=p_household_id
                and (p_after_id is null or id>p_after_id) order by id limit 100) x;
    end if;
    v_next := (v_rows->-1->>'id')::uuid;
    if p_entity='CARD' then
        select exists(select 1 from public.shared_cards where household_id=p_household_id and id>v_next) into v_more;
    else
        select exists(select 1 from public.shared_expenses where household_id=p_household_id and id>v_next) into v_more;
    end if;
    return jsonb_build_object('ok',true,'household_id',p_household_id,'revision',v_revision::text,
        'rows',v_rows,'next_id',case when v_more then v_next else null end);
end;
$fn$;

create function public.mutate_shared_finance_v1(
    p_household_id uuid,p_request_id uuid,p_operation text,p_input jsonb)
returns jsonb language plpgsql volatile security definer set search_path = '' as $fn$
declare
    v_user uuid := auth.uid(); v_home uuid; v_receipt woorisseum_private.finance_requests%rowtype;
    v_card public.shared_cards%rowtype; v_expense public.shared_expenses%rowtype;
    v_id uuid; v_card_id uuid; v_expected bigint; v_revision bigint; v_amount bigint; v_date date;
    v_person jsonb; v_card_snapshot jsonb; v_result jsonb; v_data jsonb;
    v_row jsonb; v_source text; v_mapped uuid; v_imports jsonb := '[]'::jsonb;
    v_kind text; v_payment text; v_owner jsonb; v_changed boolean := false;
begin
    if v_user is null then raise exception using errcode='42501',message='Authentication required'; end if;
    if p_household_id is null or p_request_id is null or p_operation is null
       or p_operation not in ('ADD_CARD','UPDATE_CARD','DELETE_CARD','ADD_EXPENSE','UPDATE_EXPENSE','DELETE_EXPENSE','IMPORT')
       or p_input is null or jsonb_typeof(p_input)<>'object' or octet_length(p_input::text)>2097152 then
        return woorisseum_private.finance_failure('INVALID_ARGUMENT');
    end if;
    -- 사용자→공간→업무 행 순서. 초대 수락과도 잠금 순서를 공유한다.
    perform woorisseum_private.lock_users(array[v_user]);
    select household_id into v_home from public.household_members where user_id=v_user;
    if v_home is distinct from p_household_id then return woorisseum_private.finance_failure('HOUSEHOLD_UNAVAILABLE'); end if;
    perform id from public.households where id=p_household_id and closed_at is null for update;
    if not found or not exists(select 1 from public.household_members where household_id=p_household_id and user_id=v_user)
       or (select count(*) from public.household_members where household_id=p_household_id)<>2 then
        return woorisseum_private.finance_failure('HOUSEHOLD_UNAVAILABLE');
    end if;
    select * into v_receipt from woorisseum_private.finance_requests where user_id=v_user and request_id=p_request_id;
    if found then
        if v_receipt.household_id<>p_household_id or v_receipt.operation<>p_operation or v_receipt.payload<>p_input then
            return woorisseum_private.finance_failure('REQUEST_ID_REUSED');
        end if;
        return v_receipt.result;
    end if;
    -- 잘못된 입력은 부분 저장 없이 실패한다. 예상한 데이터 오류만 변환한다.
    begin
        insert into public.finance_workspaces(household_id) values(p_household_id) on conflict do nothing;
        if p_operation in ('ADD_CARD','UPDATE_CARD','DELETE_CARD') then
            v_id := (p_input->>'id')::uuid;
            if v_id is null then return woorisseum_private.finance_failure('INVALID_ARGUMENT'); end if;
            select * into v_card from public.shared_cards where household_id=p_household_id and id=v_id;
            if p_operation='ADD_CARD' then
                if found then return woorisseum_private.finance_failure('CONFLICT'); end if;
            else
                if not found or v_card.deleted_at is not null then return woorisseum_private.finance_failure('NOT_FOUND'); end if;
                v_expected := (p_input->>'expected_revision')::bigint;
                if v_expected is null or v_expected<>v_card.revision then return woorisseum_private.finance_failure('CONFLICT'); end if;
            end if;
            if p_operation='DELETE_CARD' then
                update public.shared_cards set deleted_at=clock_timestamp(),updated_at=clock_timestamp(),
                    updated_by=v_user,revision=revision+1 where household_id=p_household_id and id=v_id returning * into v_card;
            else
                v_person := woorisseum_private.finance_person(p_household_id,p_input->>'owner_id');
                v_kind := p_input->>'kind';
                if v_person is null or v_kind is null or v_kind not in ('CREDIT','DEBIT')
                   or jsonb_typeof(p_input->'alias') is distinct from 'string'
                   or jsonb_typeof(p_input->'issuer') is distinct from 'string' then
                    return woorisseum_private.finance_failure('INVALID_ARGUMENT');
                end if;
                if p_operation='ADD_CARD' then
                    insert into public.shared_cards(household_id,id,alias,issuer,owner_snapshot,kind,created_by,updated_by)
                        values(p_household_id,v_id,woorisseum_private.finance_trim(p_input->>'alias'),woorisseum_private.finance_trim(p_input->>'issuer'),v_person,v_kind,v_user,v_user)
                        returning * into v_card;
                else
                    update public.shared_cards set alias=woorisseum_private.finance_trim(p_input->>'alias'),issuer=woorisseum_private.finance_trim(p_input->>'issuer'),
                        owner_snapshot=v_person,kind=v_kind,revision=revision+1,updated_at=clock_timestamp(),updated_by=v_user
                        where household_id=p_household_id and id=v_id returning * into v_card;
                end if;
            end if;
            v_data := woorisseum_private.finance_card_json(v_card);
            v_changed := true;
        elsif p_operation in ('ADD_EXPENSE','UPDATE_EXPENSE','DELETE_EXPENSE') then
            v_id := (p_input->>'id')::uuid;
            if v_id is null then return woorisseum_private.finance_failure('INVALID_ARGUMENT'); end if;
            select * into v_expense from public.shared_expenses where household_id=p_household_id and id=v_id;
            if p_operation='ADD_EXPENSE' then
                if found then return woorisseum_private.finance_failure('CONFLICT'); end if;
            else
                if not found or v_expense.deleted_at is not null then return woorisseum_private.finance_failure('NOT_FOUND'); end if;
                v_expected := (p_input->>'expected_revision')::bigint;
                if v_expected is null or v_expected<>v_expense.revision then return woorisseum_private.finance_failure('CONFLICT'); end if;
            end if;
            if p_operation='DELETE_EXPENSE' then
                update public.shared_expenses set deleted_at=clock_timestamp(),updated_at=clock_timestamp(),
                    updated_by=v_user,revision=revision+1 where household_id=p_household_id and id=v_id returning * into v_expense;
            else
                v_amount := (p_input->>'amount')::bigint; v_date := (p_input->>'date')::date;
                v_payment := p_input->>'payment_type';
                if v_payment is null or v_payment not in ('CASH','BANK_TRANSFER','CARD')
                    or jsonb_typeof(p_input->'amount') is distinct from 'string'
                    or (p_input ? 'merchant' and p_input->'merchant'<>'null'::jsonb and jsonb_typeof(p_input->'merchant')<>'string')
                    or (p_input ? 'memo' and p_input->'memo'<>'null'::jsonb and jsonb_typeof(p_input->'memo')<>'string') then
                    return woorisseum_private.finance_failure('INVALID_ARGUMENT');
                end if;
                v_card_id := null; v_card_snapshot := null; v_person := null;
                if v_payment='CARD' then
                    v_card_id := (p_input->>'card_id')::uuid;
                    if v_card_id is null then return woorisseum_private.finance_failure('INVALID_ARGUMENT'); end if;
                    if p_operation='UPDATE_EXPENSE' and v_expense.payment_type='CARD' and v_expense.card_id=v_card_id then
                        v_card_snapshot := v_expense.card_snapshot; v_person := v_expense.spender_snapshot;
                    else
                        select * into v_card from public.shared_cards where household_id=p_household_id and id=v_card_id and deleted_at is null;
                        if not found or v_card.owner_snapshot is null or v_card.kind is null then
                            return woorisseum_private.finance_failure('CARD_UNAVAILABLE');
                        end if;
                        v_person := woorisseum_private.finance_person(p_household_id,v_card.owner_snapshot->>'user_id');
                        if v_person is null then return woorisseum_private.finance_failure('CARD_UNAVAILABLE'); end if;
                        -- 오래된 카드 선택 뒤 소유자가 바뀌면 조용히 다른 사람에게 집계하지 않는다.
                        if p_input->>'spender_id' is distinct from v_person->>'user_id' then
                            return woorisseum_private.finance_failure('CONFLICT');
                        end if;
                        v_card_snapshot := jsonb_build_object('alias',v_card.alias,'issuer',v_card.issuer);
                    end if;
                elsif p_operation='UPDATE_EXPENSE' and v_expense.payment_type<>'CARD'
                      and p_input->>'spender_id' is not distinct from v_expense.spender_snapshot->>'user_id' then
                    v_person := v_expense.spender_snapshot;
                else
                    v_person := woorisseum_private.finance_person(p_household_id,coalesce(p_input->>'spender_id',v_user::text));
                    if v_person is null then return woorisseum_private.finance_failure('INVALID_ARGUMENT'); end if;
                end if;
                if p_operation='ADD_EXPENSE' then
                    insert into public.shared_expenses(household_id,id,amount,spent_on,merchant,memo,category,payment_type,
                        card_id,card_snapshot,spender_snapshot,created_by,updated_by)
                    values(p_household_id,v_id,v_amount,v_date,nullif(woorisseum_private.finance_trim(p_input->>'merchant'),''),nullif(woorisseum_private.finance_trim(p_input->>'memo'),''),
                        p_input->>'category',v_payment,v_card_id,v_card_snapshot,v_person,v_user,v_user) returning * into v_expense;
                else
                    update public.shared_expenses set amount=v_amount,spent_on=v_date,merchant=nullif(woorisseum_private.finance_trim(p_input->>'merchant'),''),
                        memo=nullif(woorisseum_private.finance_trim(p_input->>'memo'),''),category=p_input->>'category',payment_type=v_payment,card_id=v_card_id,
                        card_snapshot=v_card_snapshot,spender_snapshot=v_person,revision=revision+1,updated_at=clock_timestamp(),updated_by=v_user
                    where household_id=p_household_id and id=v_id returning * into v_expense;
                end if;
            end if;
            v_data := woorisseum_private.finance_expense_json(v_expense);
            v_changed := true;
        else
            -- IMPORT: 최대 카드100·지출100씩. 여러 묶음의 원자성은 보장하지 않는다.
            -- 원본 ID는 기기 내 개인 기록 식별자이며 새 공유 ID와 별도로 보존한다.
            if jsonb_typeof(p_input->'cards') is distinct from 'array' or jsonb_typeof(p_input->'expenses') is distinct from 'array' then
                return woorisseum_private.finance_failure('INVALID_ARGUMENT');
            end if;
            if jsonb_array_length(p_input->'cards')>100 or jsonb_array_length(p_input->'expenses')>100 then
                return woorisseum_private.finance_failure('IMPORT_TOO_LARGE');
            end if;
            for v_row in select value from jsonb_array_elements(p_input->'cards') loop
                v_source := v_row->>'source_id';
                if jsonb_typeof(v_row->'source_id') is distinct from 'string' or v_source='' then
                    raise exception using errcode='22023',message='Invalid source';
                end if;
                select remote_id into v_mapped from woorisseum_private.finance_imports
                    where household_id=p_household_id and user_id=v_user and entity='CARD' and source_id=v_source;
                if not found then
                    v_mapped := gen_random_uuid();
                    v_owner := nullif(v_row->'owner','null'::jsonb);
                    if jsonb_typeof(v_row->'alias') is distinct from 'string' or jsonb_typeof(v_row->'issuer') is distinct from 'string'
                       or (v_row ? 'archived' and jsonb_typeof(v_row->'archived')<>'boolean') then
                        raise exception using errcode='22023',message='Invalid card';
                    end if;
                    insert into public.shared_cards(household_id,id,alias,issuer,owner_snapshot,kind,created_by,updated_by,deleted_at)
                    values(p_household_id,v_mapped,woorisseum_private.finance_trim(v_row->>'alias'),woorisseum_private.finance_trim(v_row->>'issuer'),v_owner,v_row->>'kind',v_user,v_user,
                        case when coalesce((v_row->>'archived')::boolean,false) then clock_timestamp() else null end);
                    insert into woorisseum_private.finance_imports values(p_household_id,v_user,'CARD',v_source,v_mapped);
                    v_changed := true;
                end if;
                v_imports := v_imports || jsonb_build_array(jsonb_build_object('entity','CARD','source_id',v_source,'id',v_mapped));
            end loop;
            for v_row in select value from jsonb_array_elements(p_input->'expenses') loop
                v_source := v_row->>'source_id';
                if jsonb_typeof(v_row->'source_id') is distinct from 'string' or v_source='' then
                    raise exception using errcode='22023',message='Invalid source';
                end if;
                select remote_id into v_mapped from woorisseum_private.finance_imports
                    where household_id=p_household_id and user_id=v_user and entity='EXPENSE' and source_id=v_source;
                if not found then
                    v_mapped := gen_random_uuid(); v_card_id := null; v_card_snapshot := null;
                    v_payment := v_row->>'payment_type';
                    if v_payment='CARD' then
                        select remote_id into v_card_id from woorisseum_private.finance_imports where household_id=p_household_id
                            and user_id=v_user and entity='CARD' and source_id=v_row->>'card_source_id';
                        if not found then raise exception using errcode='22023',message='Missing imported card'; end if;
                        v_card_snapshot := v_row->'card';
                    end if;
                    if jsonb_typeof(v_row->'amount') is distinct from 'string'
                       or (v_row ? 'merchant' and v_row->'merchant'<>'null'::jsonb and jsonb_typeof(v_row->'merchant')<>'string')
                       or (v_row ? 'memo' and v_row->'memo'<>'null'::jsonb and jsonb_typeof(v_row->'memo')<>'string') then
                        raise exception using errcode='22023',message='Invalid expense';
                    end if;
                    insert into public.shared_expenses(household_id,id,amount,spent_on,merchant,memo,category,payment_type,
                        card_id,card_snapshot,spender_snapshot,created_by,updated_by)
                    values(p_household_id,v_mapped,(v_row->>'amount')::bigint,(v_row->>'date')::date,
                        nullif(woorisseum_private.finance_trim(v_row->>'merchant'),''),nullif(woorisseum_private.finance_trim(v_row->>'memo'),''),v_row->>'category',v_payment,
                        v_card_id,v_card_snapshot,nullif(v_row->'spender','null'::jsonb),v_user,v_user);
                    insert into woorisseum_private.finance_imports values(p_household_id,v_user,'EXPENSE',v_source,v_mapped);
                    v_changed := true;
                end if;
                v_imports := v_imports || jsonb_build_array(jsonb_build_object('entity','EXPENSE','source_id',v_source,'id',v_mapped));
            end loop;
            v_data := jsonb_build_object('imports',v_imports);
        end if;
        if v_changed then
            update public.finance_workspaces set revision=revision+1 where household_id=p_household_id returning revision into v_revision;
        else
            select revision into v_revision from public.finance_workspaces where household_id=p_household_id;
        end if;
        v_result := jsonb_build_object('ok',true,'household_id',p_household_id,'revision',v_revision::text,'request_id',p_request_id,'operation',p_operation,'data',v_data);
        insert into woorisseum_private.finance_requests values(v_user,p_request_id,p_household_id,p_operation,p_input,v_result);
        return v_result;
    exception
        when invalid_text_representation or numeric_value_out_of_range or datetime_field_overflow
             or invalid_datetime_format or check_violation or not_null_violation or invalid_parameter_value then
            return woorisseum_private.finance_failure('INVALID_ARGUMENT');
    end;
end;
$fn$;

revoke all on function woorisseum_private.finance_failure(text),
    woorisseum_private.finance_person(uuid,text),woorisseum_private.finance_card_json(public.shared_cards),
    woorisseum_private.finance_expense_json(public.shared_expenses) from public,anon,authenticated;
revoke all on function public.get_shared_finance_page_v1(uuid,text,uuid,bigint),
    public.mutate_shared_finance_v1(uuid,uuid,text,jsonb) from public,anon,authenticated;
grant execute on function public.get_shared_finance_page_v1(uuid,text,uuid,bigint),
    public.mutate_shared_finance_v1(uuid,uuid,text,jsonb) to authenticated;
commit;
select p.proname as function_name,
    has_function_privilege('authenticated',p.oid,'EXECUTE') as authenticated_can_execute,
    has_function_privilege('anon',p.oid,'EXECUTE') as anon_can_execute
from pg_catalog.pg_proc p join pg_catalog.pg_namespace n on n.oid=p.pronamespace
where n.nspname='public' and p.proname in ('get_shared_finance_page_v1','mutate_shared_finance_v1')
order by p.proname;
