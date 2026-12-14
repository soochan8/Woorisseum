-- Role=postgres. 서버 키 관리 암호화이며 E2EE가 아니다. 기존 기록·ID·revision을 보존한다.
-- 먼저 20261209000200_expense_spender_override.sql까지 적용한다.
-- 키를 출력하거나 SQL 문자열에 직접 넣지 않는다. Vault 키를 삭제하면 복구할 수 없다.
begin;
do $preflight$
begin
    if current_user <> 'postgres' then raise exception 'Run as postgres'; end if;
    if to_regprocedure('public.mutate_shared_finance_v4(uuid,uuid,text,jsonb)') is null then
        raise exception 'Apply finance v4 first'; end if;
    if to_regclass('vault.decrypted_secrets') is null then raise exception 'Enable Supabase Vault first'; end if;
    if (has_schema_privilege('authenticated','vault','USAGE') and has_table_privilege('authenticated','vault.decrypted_secrets','SELECT'))
       or (has_schema_privilege('anon','vault','USAGE') and has_table_privilege('anon','vault.decrypted_secrets','SELECT')) then
        raise exception 'Remove app-role Vault access before applying encryption'; end if;
end;
$preflight$;
create schema if not exists extensions;
create extension if not exists pgcrypto with schema extensions;
-- 동시 적용·키 중복 생성을 막는다. 키 재생성/교체를 자동으로 하지 않는다.
select pg_advisory_xact_lock(20361209,3);
do $key$
begin
    if not exists(select 1 from vault.decrypted_secrets where name='woorisseum_data_key_v1') then
        perform vault.create_secret(encode(extensions.gen_random_bytes(32),'hex'),
            'woorisseum_data_key_v1','Woorisseum encrypted finance fields v1. Do not delete.');
    end if;
end;
$key$;
create function woorisseum_private.data_key_v1()
returns text language plpgsql stable security definer set search_path='' as $fn$
declare v text;
begin
    select decrypted_secret into strict v from vault.decrypted_secrets where name='woorisseum_data_key_v1';
    if length(v)<>64 then raise exception 'Encryption key unavailable'; end if;
    return v;
end;
$fn$;
-- PGP AES256 + MDC. 레코드 문맥도 암호화해 복호화 시 일치를 확인한다.
create function woorisseum_private.seal_field_v1(p_value text,p_context text)
returns text language plpgsql volatile security definer set search_path='' as $fn$
begin
    if p_value is null then return null; end if;
    return 'wse:v1:'||encode(extensions.pgp_sym_encrypt(
        jsonb_build_object('context',p_context,'value',p_value)::text,
        woorisseum_private.data_key_v1(),'cipher-algo=aes256,compress-algo=0'),'base64');
end;
$fn$;
create function woorisseum_private.open_field_v1(p_value text,p_context text)
returns text language plpgsql stable security definer set search_path='' as $fn$
declare v jsonb;
begin
    if p_value is null then return null; end if;
    if left(p_value,7)<>'wse:v1:' then return p_value; end if;
    begin
        v:=extensions.pgp_sym_decrypt(decode(substr(p_value,8),'base64'),woorisseum_private.data_key_v1())::jsonb;
        if v->>'context' is distinct from p_context or jsonb_typeof(v->'value')<>'string' then
            raise exception 'Invalid encrypted field'; end if;
        return v->>'value';
    exception when others then raise exception 'Encrypted data unavailable'; end;
end;
$fn$;
-- 쓰기 시 기존 암호문도 문맥을 검증한다. 새 평문은 항상 새 salt로 암호화한다.
create function woorisseum_private.ensure_sealed_v1(p_value text,p_context text)
returns text language plpgsql volatile security definer set search_path='' as $fn$
begin
    if left(p_value,7)='wse:v1:' then
        perform woorisseum_private.open_field_v1(p_value,p_context); return p_value;
    end if;
    return woorisseum_private.seal_field_v1(p_value,p_context);
end;
$fn$;
create function woorisseum_private.crypt_person_v1(p jsonb,c text,seal boolean)
returns jsonb language plpgsql volatile security definer set search_path='' as $fn$
begin
    if p is null or p='null'::jsonb or p->>'name' is null then return p; end if;
    return jsonb_set(p,'{name}',to_jsonb(case when seal then woorisseum_private.ensure_sealed_v1(p->>'name',c)
        else woorisseum_private.open_field_v1(p->>'name',c) end));
end;
$fn$;
create function woorisseum_private.open_card_v1(p public.shared_cards)
returns public.shared_cards language plpgsql volatile security definer set search_path='' as $fn$
declare c text:='card:'||p.household_id::text||':'||p.id::text;
begin
    p.alias:=woorisseum_private.open_field_v1(p.alias,c||':alias');
    p.last_four:=woorisseum_private.open_field_v1(p.last_four,c||':last_four');
    p.owner_snapshot:=woorisseum_private.crypt_person_v1(p.owner_snapshot,c||':owner',false);
    return p;
end;
$fn$;
create function woorisseum_private.open_expense_v1(p public.shared_expenses)
returns public.shared_expenses language plpgsql volatile security definer set search_path='' as $fn$
declare c text:='expense:'||p.household_id::text||':'||p.id::text;
begin
    p.merchant:=woorisseum_private.open_field_v1(p.merchant,c||':merchant');
    p.memo:=woorisseum_private.open_field_v1(p.memo,c||':memo');
    p.spender_snapshot:=woorisseum_private.crypt_person_v1(p.spender_snapshot,c||':spender',false);
    if p.card_snapshot is not null then
        p.card_snapshot:=jsonb_set(p.card_snapshot,'{alias}',to_jsonb(woorisseum_private.open_field_v1(p.card_snapshot->>'alias',c||':card_alias')));
        if p.card_snapshot ? 'owner' then
            p.card_snapshot:=jsonb_set(p.card_snapshot,'{owner}',woorisseum_private.crypt_person_v1(p.card_snapshot->'owner',c||':card_owner',false));
        end if;
    end if;
    return p;
end;
$fn$;
create function woorisseum_private.open_receipt_v1(p woorisseum_private.finance_requests)
returns woorisseum_private.finance_requests language plpgsql stable security definer set search_path='' as $fn$
declare c text:='request:'||p.user_id::text||':'||p.request_id::text||':'||p.household_id::text;
begin
    if jsonb_typeof(p.payload->'_wse_v1')='string' and p.payload-'_wse_v1'='{}'::jsonb and left(p.payload->>'_wse_v1',7)='wse:v1:' then p.payload:=woorisseum_private.open_field_v1(p.payload->>'_wse_v1',c||':payload')::jsonb; end if;
    if jsonb_typeof(p.result->'_wse_v1')='string' and p.result-'_wse_v1'='{}'::jsonb and left(p.result->>'_wse_v1',7)='wse:v1:' then p.result:=woorisseum_private.open_field_v1(p.result->>'_wse_v1',c||':result')::jsonb; end if;
    return p;
end;
$fn$;
create function woorisseum_private.protect_finance_fields_v1()
returns trigger language plpgsql security definer set search_path='' as $fn$
declare c text;
begin
    if tg_table_name='shared_cards' then
        c:='card:'||new.household_id::text||':'||new.id::text;
        if woorisseum_private.open_field_v1(new.last_four,c||':last_four') is not null
           and woorisseum_private.open_field_v1(new.last_four,c||':last_four') !~ '^[0-9]{4}$' then
            raise exception using errcode='23514',message='Invalid card suffix'; end if;
        if woorisseum_private.finance_trim(woorisseum_private.open_field_v1(new.alias,c||':alias'))='' then
            raise exception using errcode='23514',message='Invalid card alias'; end if;
        new.alias:=woorisseum_private.ensure_sealed_v1(new.alias,c||':alias');
        new.last_four:=woorisseum_private.ensure_sealed_v1(new.last_four,c||':last_four');
        new.owner_snapshot:=woorisseum_private.crypt_person_v1(new.owner_snapshot,c||':owner',true);
    elsif tg_table_name='shared_expenses' then
        c:='expense:'||new.household_id::text||':'||new.id::text;
        new.merchant:=woorisseum_private.ensure_sealed_v1(new.merchant,c||':merchant');
        new.memo:=woorisseum_private.ensure_sealed_v1(new.memo,c||':memo');
        new.spender_snapshot:=woorisseum_private.crypt_person_v1(new.spender_snapshot,c||':spender',true);
        if new.card_snapshot is not null then
            new.card_snapshot:=jsonb_set(new.card_snapshot,'{alias}',to_jsonb(woorisseum_private.ensure_sealed_v1(new.card_snapshot->>'alias',c||':card_alias')));
            if new.card_snapshot ? 'owner' then
                new.card_snapshot:=jsonb_set(new.card_snapshot,'{owner}',woorisseum_private.crypt_person_v1(new.card_snapshot->'owner',c||':card_owner',true));
            end if;
        end if;
    else
        c:='request:'||new.user_id::text||':'||new.request_id::text||':'||new.household_id::text;
        if jsonb_typeof(new.payload->'_wse_v1')='string' and new.payload-'_wse_v1'='{}'::jsonb and left(new.payload->>'_wse_v1',7)='wse:v1:' then
            perform woorisseum_private.open_field_v1(new.payload->>'_wse_v1',c||':payload');
        else new.payload:=jsonb_build_object('_wse_v1',woorisseum_private.seal_field_v1(new.payload::text,c||':payload')); end if;
        if jsonb_typeof(new.result->'_wse_v1')='string' and new.result-'_wse_v1'='{}'::jsonb and left(new.result->>'_wse_v1',7)='wse:v1:' then
            perform woorisseum_private.open_field_v1(new.result->>'_wse_v1',c||':result');
        else new.result:=jsonb_build_object('_wse_v1',woorisseum_private.seal_field_v1(new.result::text,c||':result')); end if;
    end if;
    return new;
end;
$fn$;
alter table public.shared_cards drop constraint shared_cards_last_four_check;
alter table public.shared_cards add constraint shared_cards_last_four_encrypted check(last_four is null or left(last_four,7)='wse:v1:') not valid;
create trigger protect_card_fields before insert or update on public.shared_cards for each row execute function woorisseum_private.protect_finance_fields_v1();
create trigger protect_expense_fields before insert or update on public.shared_expenses for each row execute function woorisseum_private.protect_finance_fields_v1();
create trigger protect_finance_receipts before insert or update on woorisseum_private.finance_requests for each row execute function woorisseum_private.protect_finance_fields_v1();

create or replace function woorisseum_private.finance_card_json(p public.shared_cards)
returns jsonb language plpgsql volatile set search_path = '' as $fn$
begin
    p:=woorisseum_private.open_card_v1(p);
    return jsonb_build_object('id',p.id,'alias',p.alias,'issuer',p.issuer,'owner',p.owner_snapshot,
        'kind',p.kind,'last_four',p.last_four,'revision',p.revision::text,'deleted',p.deleted_at is not null);
end;
$fn$;

create or replace function woorisseum_private.finance_expense_json(p public.shared_expenses)
returns jsonb language plpgsql volatile set search_path = '' as $fn$
begin
    p:=woorisseum_private.open_expense_v1(p);
    return jsonb_build_object('id',p.id,'amount',p.amount::text,'date',p.spent_on::text,
        'merchant',p.merchant,'memo',p.memo,'category',p.category,'payment_type',p.payment_type,
        'card_id',p.card_id,'card',p.card_snapshot,'spender',p.spender_snapshot,'tags',to_jsonb(p.tags),
        'revision',p.revision::text,'deleted',p.deleted_at is not null);
end;
$fn$;

create or replace function public.mutate_shared_finance_v1(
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
    v_receipt:=woorisseum_private.open_receipt_v1(v_receipt);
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
    v_card:=woorisseum_private.open_card_v1(v_card);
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
    v_expense:=woorisseum_private.open_expense_v1(v_expense);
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
    v_card:=woorisseum_private.open_card_v1(v_card);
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

create or replace function public.mutate_shared_finance_v3(p_household_id uuid,p_request_id uuid,p_operation text,p_input jsonb)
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
    v_receipt:=woorisseum_private.open_receipt_v1(v_receipt);
    v_result:=public.mutate_shared_finance_v2(p_household_id,p_request_id,p_operation,p_input);
    if not coalesce((v_result->>'ok')::boolean,false) or v_receipt.request_id is not null then return v_result; end if;
    update public.shared_cards set last_four=case when p_input ? 'last_four' then v_last else last_four end
        where household_id=p_household_id and id=(p_input->>'id')::uuid returning * into v_card;
    v_result:=jsonb_set(v_result,'{data}',woorisseum_private.finance_card_json(v_card));
    update woorisseum_private.finance_requests set result=v_result where user_id=v_user and request_id=p_request_id;
    return v_result;
end;
$fn$;

create or replace function public.mutate_shared_finance_v4(p_household_id uuid,p_request_id uuid,p_operation text,p_input jsonb)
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
    v_receipt:=woorisseum_private.open_receipt_v1(v_receipt);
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
    v_old:=woorisseum_private.open_expense_v1(v_old);
        if not found then return woorisseum_private.finance_failure('NOT_FOUND'); end if;
        if v_old.revision<>v_expected then return woorisseum_private.finance_failure('CONFLICT'); end if;
        -- 다른 가계부 사용자·탈퇴자를 임의로 귀속자로 지정할 수 없다.
        v_person := woorisseum_private.finance_person(p_household_id,p_input->>'spender_id');
        if v_person is null then return woorisseum_private.finance_failure('INVALID_ARGUMENT'); end if;
        if v_old.payment_type='CARD' and v_old.card_id=v_card_id then
            v_owner := case when v_old.card_snapshot ? 'owner' then v_old.card_snapshot->'owner' else v_old.spender_snapshot end;
        else
            select * into v_card from public.shared_cards where household_id=p_household_id and id=v_card_id and deleted_at is null;
    v_card:=woorisseum_private.open_card_v1(v_card);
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

-- 영속 레코드는 암호문만 남긴다. 값·revision·과거 요청 ID는 그대로 유지한다.
update public.shared_cards set last_four=last_four;
update public.shared_expenses set memo=memo;
update woorisseum_private.finance_requests set payload=payload;
alter table public.shared_cards validate constraint shared_cards_last_four_encrypted;
-- 구 AI 엔드포인트와 결과는 앱 접근을 종료한다. 과거 결과는 삭제하지 않고 암호화한다.
do $legacy$
begin
    if to_regprocedure('public.begin_expense_capture_analysis_v1(uuid,text)') is not null then
        execute 'revoke all on function public.begin_expense_capture_analysis_v1(uuid,text) from public,anon,authenticated,service_role';
    end if;
    if to_regclass('public.expense_capture_analyses') is not null then
        update public.expense_capture_analyses set result=jsonb_build_object('_wse_v1',woorisseum_private.seal_field_v1(result::text,
            'capture:'||user_id::text||':'||request_id::text)) where result is not null and not result ? '_wse_v1';
        revoke all on public.expense_capture_analyses from public,anon,authenticated,service_role;
    end if;
    if to_regprocedure('public.reserve_card_analysis_v1()') is not null then
        execute 'revoke all on function public.reserve_card_analysis_v1() from public,anon,authenticated,service_role';
    end if;
end;
$legacy$;
-- 앱 역할과 서비스 역할의 범용 복호화 함수 접근을 차단한다. 권한 검증된 금융 RPC만 내부 호출한다.
revoke all on function woorisseum_private.data_key_v1() from public,anon,authenticated,service_role;
revoke all on function woorisseum_private.seal_field_v1(text,text) from public,anon,authenticated,service_role;
revoke all on function woorisseum_private.open_field_v1(text,text) from public,anon,authenticated,service_role;
revoke all on function woorisseum_private.ensure_sealed_v1(text,text) from public,anon,authenticated,service_role;
revoke all on function woorisseum_private.crypt_person_v1(jsonb,text,boolean) from public,anon,authenticated,service_role;
revoke all on function woorisseum_private.open_card_v1(public.shared_cards) from public,anon,authenticated,service_role;
revoke all on function woorisseum_private.open_expense_v1(public.shared_expenses) from public,anon,authenticated,service_role;
revoke all on function woorisseum_private.open_receipt_v1(woorisseum_private.finance_requests) from public,anon,authenticated,service_role;
revoke all on function woorisseum_private.protect_finance_fields_v1() from public,anon,authenticated,service_role;
commit;
-- true / false / false만 출력하며 키·뒷번호·원문은 출력하지 않는다.
select (select bool_and(last_four is null or left(last_four,7)='wse:v1:') from public.shared_cards) is not false as card_fields_encrypted,
    has_function_privilege('authenticated','woorisseum_private.data_key_v1()','EXECUTE') as app_can_read_key,
    has_function_privilege('anon','public.mutate_shared_finance_v4(uuid,uuid,text,jsonb)','EXECUTE') as anon_can_write;
