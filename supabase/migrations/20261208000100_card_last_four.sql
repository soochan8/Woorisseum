-- Role=postgres. 기존 카드 번호는 추정하지 않고 null로 보존한다.
begin;
alter table public.shared_cards add column last_four text check(last_four ~ '^[0-9]{4}$');
create or replace function woorisseum_private.finance_card_json(p public.shared_cards)
returns jsonb language sql immutable set search_path = '' as $fn$
    select jsonb_build_object('id',p.id,'alias',p.alias,'issuer',p.issuer,'owner',p.owner_snapshot,
        'kind',p.kind,'last_four',p.last_four,'revision',p.revision::text,'deleted',p.deleted_at is not null);
$fn$;
create function public.mutate_shared_finance_v3(p_household_id uuid,p_request_id uuid,p_operation text,p_input jsonb)
returns jsonb language plpgsql volatile security definer set search_path = '' as $fn$
declare v_user uuid:=auth.uid(); v_receipt woorisseum_private.finance_requests%rowtype;
    v_result jsonb; v_card public.shared_cards%rowtype; v_last text;
begin
    if v_user is null then raise exception using errcode='42501',message='Authentication required'; end if;
    if p_operation is null or p_operation not in ('ADD_CARD','UPDATE_CARD') then
        return public.mutate_shared_finance_v2(p_household_id,p_request_id,p_operation,p_input);
    end if;
    if p_request_id is null or p_input is null or jsonb_typeof(p_input)<>'object' then
        return woorisseum_private.finance_failure('INVALID_ARGUMENT');
    end if;
    v_last:=p_input->>'last_four';
    if v_last is not null and (jsonb_typeof(p_input->'last_four')<>'string' or v_last !~ '^[0-9]{4}$') then
        return woorisseum_private.finance_failure('INVALID_ARGUMENT');
    end if;
    perform woorisseum_private.lock_users(array[v_user]);
    -- 최신 권한·revision·중복 요청 검사는 기존 명령과 같은 트랜잭션에서 수행한다.
    select * into v_receipt from woorisseum_private.finance_requests where user_id=v_user and request_id=p_request_id;
    v_result:=public.mutate_shared_finance_v2(p_household_id,p_request_id,p_operation,p_input);
    if not coalesce((v_result->>'ok')::boolean,false) or v_receipt.request_id is not null then return v_result; end if;
    update public.shared_cards set last_four=case when p_input ? 'last_four' then v_last else last_four end
        where household_id=p_household_id and id=(p_input->>'id')::uuid returning * into v_card;
    v_result:=jsonb_set(v_result,'{data}',woorisseum_private.finance_card_json(v_card));
    update woorisseum_private.finance_requests set result=v_result where user_id=v_user and request_id=p_request_id;
    return v_result;
end;
$fn$;
revoke all on function public.mutate_shared_finance_v3(uuid,uuid,text,jsonb) from public,anon,authenticated;
grant execute on function public.mutate_shared_finance_v3(uuid,uuid,text,jsonb) to authenticated;
commit;
select has_function_privilege('authenticated','public.mutate_shared_finance_v3(uuid,uuid,text,jsonb)','EXECUTE') as authenticated_can_execute,
    has_function_privilege('anon','public.mutate_shared_finance_v3(uuid,uuid,text,jsonb)','EXECUTE') as anon_can_execute;
