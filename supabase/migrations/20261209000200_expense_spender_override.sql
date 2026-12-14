-- 기존 카드 지출만 귀속자를 명시적으로 수정한다. 신규 지출은 기존 카드 소유자 정책을 유지한다.
begin;
create function public.mutate_shared_finance_v4(p_household_id uuid,p_request_id uuid,p_operation text,p_input jsonb)
returns jsonb language plpgsql volatile security definer set search_path = '' as $fn$
declare
    v_user uuid := auth.uid(); v_receipt woorisseum_private.finance_requests%rowtype;
    v_old public.shared_expenses%rowtype; v_row public.shared_expenses%rowtype;
    v_card public.shared_cards%rowtype; v_id uuid; v_card_id uuid; v_expected bigint;
    v_person jsonb; v_owner jsonb; v_input jsonb; v_result jsonb;
begin
    if v_user is null then raise exception using errcode='42501',message='Authentication required'; end if;
    if p_operation is distinct from 'UPDATE_EXPENSE' or p_input->'allow_card_spender_override' is distinct from 'true'::jsonb then
        return public.mutate_shared_finance_v3(p_household_id,p_request_id,p_operation,p_input);
    end if;
    if p_request_id is null or p_input is null or jsonb_typeof(p_input)<>'object' or octet_length(p_input::text)>2097152
       or p_input->>'payment_type' is distinct from 'CARD' then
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
    if found then
        if v_receipt.household_id<>p_household_id or v_receipt.operation<>p_operation or v_receipt.payload<>p_input then
            return woorisseum_private.finance_failure('REQUEST_ID_REUSED');
        end if;
        return v_receipt.result;
    end if;
    begin
        v_id := (p_input->>'id')::uuid; v_card_id := (p_input->>'card_id')::uuid;
        v_expected := (p_input->>'expected_revision')::bigint;
        if v_id is null or v_card_id is null or v_expected is null then return woorisseum_private.finance_failure('INVALID_ARGUMENT'); end if;
        select * into v_old from public.shared_expenses where household_id=p_household_id and id=v_id and deleted_at is null;
        if not found then return woorisseum_private.finance_failure('NOT_FOUND'); end if;
        if v_old.revision<>v_expected then return woorisseum_private.finance_failure('CONFLICT'); end if;
        -- 다른 가계부 사용자·탈퇴자를 임의로 귀속자로 지정할 수 없다.
        v_person := woorisseum_private.finance_person(p_household_id,p_input->>'spender_id');
        if v_person is null then return woorisseum_private.finance_failure('INVALID_ARGUMENT'); end if;
        if v_old.payment_type='CARD' and v_old.card_id=v_card_id then
            v_owner := case when v_old.card_snapshot ? 'owner' then v_old.card_snapshot->'owner' else v_old.spender_snapshot end;
        else
            select * into v_card from public.shared_cards where household_id=p_household_id and id=v_card_id and deleted_at is null;
            if not found or v_card.owner_snapshot is null or v_card.kind is null then return woorisseum_private.finance_failure('CARD_UNAVAILABLE'); end if;
            v_owner := v_card.owner_snapshot;
        end if;
        -- 금액·태그·카드·버전·권한·중복 검증은 기존 함수와 같은 트랜잭션에서 재사용한다.
        v_input := jsonb_set(p_input,'{spender_id}',coalesce(v_owner->'user_id','null'::jsonb));
        v_result := public.mutate_shared_finance_v2(p_household_id,p_request_id,p_operation,v_input);
        if not coalesce((v_result->>'ok')::boolean,false) then return v_result; end if;
        update public.shared_expenses set spender_snapshot=v_person,
            card_snapshot=jsonb_set(card_snapshot,'{owner}',coalesce(v_owner,'null'::jsonb))
            where household_id=p_household_id and id=v_id returning * into v_row;
        v_result := jsonb_set(v_result,'{data}',woorisseum_private.finance_expense_json(v_row));
        -- 재시도는 사용자가 제출한 원래 입력으로 비교하고 같은 결과를 반환한다.
        update woorisseum_private.finance_requests set payload=p_input,result=v_result where user_id=v_user and request_id=p_request_id;
        return v_result;
    exception when invalid_text_representation or numeric_value_out_of_range then
        return woorisseum_private.finance_failure('INVALID_ARGUMENT');
    end;
end;
$fn$;
revoke all on function public.mutate_shared_finance_v4(uuid,uuid,text,jsonb) from public,anon,authenticated;
grant execute on function public.mutate_shared_finance_v4(uuid,uuid,text,jsonb) to authenticated;
commit;
select has_function_privilege('authenticated','public.mutate_shared_finance_v4(uuid,uuid,text,jsonb)','EXECUTE') as authenticated_can_execute,
    has_function_privilege('anon','public.mutate_shared_finance_v4(uuid,uuid,text,jsonb)','EXECUTE') as anon_can_execute;
