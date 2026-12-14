-- Role=postgres. 20261209000300_private_data_encryption.sql 이후 전체 실행.
-- 새 태그는 생활비 집계 제외다. 카드 실제 사용액·실적 인정 여부와 별개다.
begin;
do $check$
begin
    if current_user<>'postgres' then raise exception 'Run as postgres'; end if;
    if to_regprocedure('woorisseum_private.open_receipt_v1(woorisseum_private.finance_requests)') is null then
        raise exception 'Apply private-data encryption migration first'; end if;
end;
$check$;
create function woorisseum_private.expense_tags_valid_v1(tags text[])
returns boolean language sql immutable set search_path='' as $fn$
    select tags is not null and tags <@ array['REDUCIBLE','FIXED_COST','EXCLUDED']::text[]
        and array_position(tags,null) is null and cardinality(tags)<=3
        and cardinality(tags)=(select count(distinct tag) from unnest(tags) tag);
$fn$;
revoke all on function woorisseum_private.expense_tags_valid_v1(text[]) from public,anon,authenticated,service_role;
alter table public.shared_expenses drop constraint shared_expenses_tags_check;
alter table public.shared_expenses add constraint shared_expenses_tags_check check(woorisseum_private.expense_tags_valid_v1(tags));
create or replace function public.mutate_shared_finance_v2(p_household_id uuid,p_request_id uuid,p_operation text,p_input jsonb)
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
    if jsonb_array_length(p_input->'tags')>3 or exists(select 1 from jsonb_array_elements(p_input->'tags') t
        where jsonb_typeof(t)<>'string' or t#>>'{}' not in ('REDUCIBLE','FIXED_COST','EXCLUDED')) then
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
    v_receipt:=woorisseum_private.open_receipt_v1(v_receipt);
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

create function public.mutate_shared_finance_v5(p_household_id uuid,p_request_id uuid,p_operation text,p_input jsonb)
returns jsonb language plpgsql volatile security definer set search_path='' as $fn$
declare
    v_user uuid:=auth.uid(); v_receipt woorisseum_private.finance_requests%rowtype;
    v_targets jsonb; v_patch jsonb; v_target jsonb; v_row public.shared_expenses%rowtype;
    v_card public.shared_cards%rowtype; v_owner jsonb; v_spender text; v_payment text; v_card_id uuid;
    v_id uuid; v_expected bigint; v_tags text[]; v_add text[]; v_remove text[];
    v_input jsonb; v_result jsonb; v_failure jsonb; v_rows jsonb:='[]'::jsonb; v_revision bigint;
begin
    if v_user is null then raise exception using errcode='42501',message='Authentication required'; end if;
    if p_operation is distinct from 'BATCH_UPDATE_EXPENSES' then
        return public.mutate_shared_finance_v4(p_household_id,p_request_id,p_operation,p_input);
    end if;
    if p_household_id is null or p_request_id is null or p_input is null or jsonb_typeof(p_input)<>'object'
        or octet_length(p_input::text)>2097152 then return woorisseum_private.finance_failure('INVALID_ARGUMENT'); end if;
    perform woorisseum_private.lock_users(array[v_user]);
    if woorisseum_private.current_household_id() is distinct from p_household_id then
        return woorisseum_private.finance_failure('HOUSEHOLD_UNAVAILABLE'); end if;
    perform id from public.households where id=p_household_id and closed_at is null for update;
    if not found or (select count(*) from public.household_members where household_id=p_household_id)<>2 then
        return woorisseum_private.finance_failure('HOUSEHOLD_UNAVAILABLE'); end if;
    select * into v_receipt from woorisseum_private.finance_requests where user_id=v_user and request_id=p_request_id;
    v_receipt:=woorisseum_private.open_receipt_v1(v_receipt);
    if found then
        if v_receipt.household_id<>p_household_id or v_receipt.operation<>p_operation or v_receipt.payload<>p_input then
            return woorisseum_private.finance_failure('REQUEST_ID_REUSED'); end if;
        return v_receipt.result;
    end if;
    v_targets:=p_input->'targets';v_patch:=p_input->'patch';
    if jsonb_typeof(v_targets) is distinct from 'array' or jsonb_typeof(v_patch) is distinct from 'object' then
        return woorisseum_private.finance_failure('INVALID_ARGUMENT'); end if;
    if jsonb_array_length(v_targets) not between 1 and 100 or
       (select count(distinct t->>'id') from jsonb_array_elements(v_targets) t)<>jsonb_array_length(v_targets) or
       exists(select 1 from jsonb_object_keys(v_patch) k where k not in ('date','category','spender_id','payment_type','card_id','add_tags','remove_tags')) or
       jsonb_typeof(v_patch->'add_tags') is distinct from 'array' or jsonb_typeof(v_patch->'remove_tags') is distinct from 'array' then
        return woorisseum_private.finance_failure('INVALID_ARGUMENT'); end if;
    if exists(select 1 from jsonb_array_elements((v_patch->'add_tags')||(v_patch->'remove_tags')) t
        where jsonb_typeof(t)<>'string' or t#>>'{}' not in ('REDUCIBLE','FIXED_COST','EXCLUDED')) then
        return woorisseum_private.finance_failure('INVALID_ARGUMENT'); end if;
    select coalesce(array_agg(value),'{}'::text[]) into v_add from jsonb_array_elements_text(v_patch->'add_tags');
    select coalesce(array_agg(value),'{}'::text[]) into v_remove from jsonb_array_elements_text(v_patch->'remove_tags');
    if not woorisseum_private.expense_tags_valid_v1(v_add) or not woorisseum_private.expense_tags_valid_v1(v_remove)
       or v_add && v_remove or (v_patch - array['add_tags','remove_tags']='{}'::jsonb and cardinality(v_add)+cardinality(v_remove)=0) then
        return woorisseum_private.finance_failure('INVALID_ARGUMENT'); end if;
    -- 한 건이라도 실패하면 이 블록의 수정·버전·개별 영수증 전부 롤백한다.
    begin
        if (v_patch ? 'date' and (jsonb_typeof(v_patch->'date')<>'string' or (v_patch->>'date') !~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}$'))
            or (v_patch ? 'category' and coalesce(v_patch->>'category','') not in ('FIXED','VARIABLE','IMPULSE'))
            or (v_patch ? 'spender_id' and woorisseum_private.finance_person(p_household_id,v_patch->>'spender_id') is null)
            or (v_patch ? 'payment_type' and coalesce(v_patch->>'payment_type','') not in ('CASH','BANK_TRANSFER','CARD'))
            or (v_patch ? 'card_id' and v_patch->>'payment_type' is distinct from 'CARD') then
            v_failure:=woorisseum_private.finance_failure('INVALID_ARGUMENT');raise sqlstate 'P0002'; end if;
        for v_target in select value from jsonb_array_elements(v_targets) loop
            v_id:=(v_target->>'id')::uuid;v_expected:=(v_target->>'expected_revision')::bigint;
            if v_id is null or v_expected is null or v_expected<1 then
                v_failure:=woorisseum_private.finance_failure('INVALID_ARGUMENT');raise sqlstate 'P0002'; end if;
            select * into v_row from public.shared_expenses where household_id=p_household_id and id=v_id and deleted_at is null for update;
            v_row:=woorisseum_private.open_expense_v1(v_row);
            if not found then v_failure:=woorisseum_private.finance_failure('NOT_FOUND');raise sqlstate 'P0002'; end if;
            if v_row.revision<>v_expected then v_failure:=woorisseum_private.finance_failure('CONFLICT');raise sqlstate 'P0002'; end if;
            v_payment:=coalesce(v_patch->>'payment_type',v_row.payment_type);v_card_id:=v_row.card_id;
            v_spender:=coalesce(v_patch->>'spender_id',v_row.spender_snapshot->>'user_id');
            if v_patch ? 'payment_type' then
                v_card_id:=null;
                if v_payment='CARD' then
                    v_card_id:=(v_patch->>'card_id')::uuid;
                    select * into v_card from public.shared_cards where household_id=p_household_id and id=v_card_id and deleted_at is null;
                    v_card:=woorisseum_private.open_card_v1(v_card);
                    if not found or v_card.owner_snapshot is null or v_card.kind is null then
                        v_failure:=woorisseum_private.finance_failure('CARD_UNAVAILABLE');raise sqlstate 'P0002'; end if;
                    v_spender:=coalesce(v_patch->>'spender_id',v_card.owner_snapshot->>'user_id');
                end if;
            end if;
            select coalesce(array_agg(distinct tag order by tag),'{}'::text[]) into v_tags from unnest(v_row.tags||v_add) tag where not(tag=any(v_remove));
            v_input:=jsonb_build_object('id',v_id,'expected_revision',v_expected::text,
                'amount',v_row.amount::text,'date',coalesce(v_patch->>'date',v_row.spent_on::text),
                'category',coalesce(v_patch->>'category',v_row.category),'merchant',v_row.merchant,'memo',v_row.memo,
                'spender_id',v_spender,'payment_type',v_payment,'card_id',v_card_id,'tags',to_jsonb(v_tags),
                'allow_card_spender_override',v_payment='CARD');
            v_result:=public.mutate_shared_finance_v4(p_household_id,gen_random_uuid(),'UPDATE_EXPENSE',v_input);
            if not coalesce((v_result->>'ok')::boolean,false) then v_failure:=v_result;raise sqlstate 'P0002'; end if;
            v_rows:=v_rows||jsonb_build_array(v_result->'data');
        end loop;
        select revision into v_revision from public.finance_workspaces where household_id=p_household_id;
        v_result:=jsonb_build_object('ok',true,'household_id',p_household_id,'revision',v_revision::text,
            'request_id',p_request_id,'operation',p_operation,'data',jsonb_build_object('expenses',v_rows));
        insert into woorisseum_private.finance_requests values(v_user,p_request_id,p_household_id,p_operation,p_input,v_result);
        return v_result;
    exception when no_data_found then return coalesce(v_failure,woorisseum_private.finance_failure('INVALID_ARGUMENT'));
        when invalid_text_representation or numeric_value_out_of_range or invalid_datetime_format or datetime_field_overflow then
            return woorisseum_private.finance_failure('INVALID_ARGUMENT');
    end;
end;
$fn$;
revoke all on function public.mutate_shared_finance_v5(uuid,uuid,text,jsonb) from public,anon,authenticated;
grant execute on function public.mutate_shared_finance_v5(uuid,uuid,text,jsonb) to authenticated;
commit;
select has_function_privilege('authenticated','public.mutate_shared_finance_v5(uuid,uuid,text,jsonb)','EXECUTE') as authenticated_can_execute,
    has_function_privilege('anon','public.mutate_shared_finance_v5(uuid,uuid,text,jsonb)','EXECUTE') as anon_can_execute;
