-- 지출 태그. 기존 금융 schema/RPC/Realtime 세 파일 적용 후 Role=postgres에서 전체 실행.
-- 기존 지출은 무태그로 보존한다. 태그 변경도 기존 금융 버전·Realtime 경로를 사용한다.
begin;
do $check$
begin
    if current_user <> 'postgres' then raise exception 'Run as postgres'; end if;
    if to_regprocedure('public.mutate_shared_finance_v1(uuid,uuid,text,jsonb)') is null then
        raise exception 'Apply finance migrations first';
    end if;
end;
$check$;
alter table public.shared_expenses add column tags text[] not null default '{}'::text[]
    check (tags <@ array['REDUCIBLE','FIXED_COST']::text[] and array_position(tags,null) is null
        and cardinality(tags)<=2 and (cardinality(tags)<2 or tags[1]<>tags[2]));

-- 이전 앱의 v1 응답에도 태그를 포함한다. v1 수정은 기존 태그를 그대로 보존한다.
create or replace function woorisseum_private.finance_expense_json(p public.shared_expenses)
returns jsonb language sql immutable set search_path = '' as $fn$
    select jsonb_build_object('id',p.id,'amount',p.amount::text,'date',p.spent_on::text,
        'merchant',p.merchant,'memo',p.memo,'category',p.category,'payment_type',p.payment_type,
        'card_id',p.card_id,'card',p.card_snapshot,'spender',p.spender_snapshot,'tags',to_jsonb(p.tags),
        'revision',p.revision::text,'deleted',p.deleted_at is not null);
$fn$;

create function public.mutate_shared_finance_v2(p_household_id uuid,p_request_id uuid,p_operation text,p_input jsonb)
returns jsonb language plpgsql volatile security definer set search_path = '' as $fn$
declare
    v_user uuid:=auth.uid(); v_tags text[]; v_receipt woorisseum_private.finance_requests%rowtype;
    v_existing boolean; v_result jsonb; v_row public.shared_expenses%rowtype; v_id uuid; v_expected bigint; v_revision bigint;
begin
    if v_user is null then raise exception using errcode='42501',message='Authentication required'; end if;
    if p_operation is null or p_input is null or jsonb_typeof(p_input)<>'object' or p_request_id is null
        or p_household_id is null or octet_length(p_input::text)>2097152 then
        return woorisseum_private.finance_failure('INVALID_ARGUMENT');
    end if;
    if p_operation not in ('ADD_EXPENSE','UPDATE_EXPENSE','SET_EXPENSE_TAGS') then
        return public.mutate_shared_finance_v1(p_household_id,p_request_id,p_operation,p_input);
    end if;
    if jsonb_typeof(p_input->'tags') is distinct from 'array' then
        return woorisseum_private.finance_failure('INVALID_ARGUMENT');
    end if;
    if jsonb_array_length(p_input->'tags')>2 or exists(select 1 from jsonb_array_elements(p_input->'tags') t
        where jsonb_typeof(t)<>'string' or t#>>'{}' not in ('REDUCIBLE','FIXED_COST')) then
        return woorisseum_private.finance_failure('INVALID_ARGUMENT');
    end if;
    select coalesce(array_agg(value order by value),'{}'::text[]) into v_tags from jsonb_array_elements_text(p_input->'tags');
    if cardinality(v_tags)<>(select count(distinct value) from unnest(v_tags) value) then
        return woorisseum_private.finance_failure('INVALID_ARGUMENT');
    end if;
    perform woorisseum_private.lock_users(array[v_user]);
    if woorisseum_private.current_household_id() is distinct from p_household_id then
        return woorisseum_private.finance_failure('HOUSEHOLD_UNAVAILABLE');
    end if;
    perform id from public.households where id=p_household_id and closed_at is null for update;
    if not found or (select count(*) from public.household_members where household_id=p_household_id)<>2 then
        return woorisseum_private.finance_failure('HOUSEHOLD_UNAVAILABLE');
    end if;
    select * into v_receipt from woorisseum_private.finance_requests where user_id=v_user and request_id=p_request_id;
    v_existing:=found;
    if v_existing then
        if v_receipt.household_id<>p_household_id or v_receipt.operation<>p_operation or v_receipt.payload<>p_input then
            return woorisseum_private.finance_failure('REQUEST_ID_REUSED');
        end if;
        return v_receipt.result;
    end if;
    begin
        v_id:=(p_input->>'id')::uuid;
        if v_id is null then return woorisseum_private.finance_failure('INVALID_ARGUMENT'); end if;
        if p_operation='SET_EXPENSE_TAGS' then
            select * into v_row from public.shared_expenses where household_id=p_household_id and id=v_id and deleted_at is null;
            if not found then return woorisseum_private.finance_failure('NOT_FOUND'); end if;
            v_expected:=(p_input->>'expected_revision')::bigint;
            if v_expected is null or v_expected<>v_row.revision then return woorisseum_private.finance_failure('CONFLICT'); end if;
            update public.shared_expenses set tags=v_tags,revision=revision+1,updated_by=v_user,updated_at=clock_timestamp()
                where household_id=p_household_id and id=v_id returning * into v_row;
            update public.finance_workspaces set revision=revision+1 where household_id=p_household_id returning revision into v_revision;
            v_result:=jsonb_build_object('ok',true,'household_id',p_household_id,'revision',v_revision::text,
                'request_id',p_request_id,'operation',p_operation,'data',woorisseum_private.finance_expense_json(v_row));
            insert into woorisseum_private.finance_requests values(v_user,p_request_id,p_household_id,p_operation,p_input,v_result);
            return v_result;
        end if;
        -- 기존 검증·카드 소유자 정책을 재사용한다. 전체 함수는 한 트랜잭션으로 확정된다.
        v_result:=public.mutate_shared_finance_v1(p_household_id,p_request_id,p_operation,p_input);
        if not coalesce((v_result->>'ok')::boolean,false) then return v_result; end if;
        update public.shared_expenses set tags=v_tags where household_id=p_household_id and id=v_id returning * into v_row;
        v_result:=jsonb_set(v_result,'{data}',woorisseum_private.finance_expense_json(v_row));
        update woorisseum_private.finance_requests set result=v_result where user_id=v_user and request_id=p_request_id;
        return v_result;
    exception when invalid_text_representation or numeric_value_out_of_range then
        return woorisseum_private.finance_failure('INVALID_ARGUMENT');
    end;
end;
$fn$;
revoke all on function public.mutate_shared_finance_v2(uuid,uuid,text,jsonb) from public,anon,authenticated;
grant execute on function public.mutate_shared_finance_v2(uuid,uuid,text,jsonb) to authenticated;
commit;
select 'mutate_shared_finance_v2' as function_name,
    has_function_privilege('authenticated','public.mutate_shared_finance_v2(uuid,uuid,text,jsonb)','EXECUTE') as authenticated_can_execute,
    has_function_privilege('anon','public.mutate_shared_finance_v2(uuid,uuid,text,jsonb)','EXECUTE') as anon_can_execute;
