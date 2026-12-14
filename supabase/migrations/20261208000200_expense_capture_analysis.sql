-- 분석은 지출 저장과 별개다. 사용자 확인 전에는 shared_expenses에 쓰지 않는다.
begin;
create table public.expense_capture_analyses (
    user_id uuid not null references auth.users(id) on delete cascade,
    request_id uuid not null,
    image_hash text not null check (image_hash ~ '^[a-f0-9]{64}$'),
    created_at timestamptz not null default clock_timestamp(),
    status text not null default 'RUNNING' check(status in ('RUNNING','SUCCEEDED','FAILED')),
    result jsonb,
    primary key(user_id,request_id)
);
alter table public.expense_capture_analyses enable row level security;
revoke all on public.expense_capture_analyses from public,anon,authenticated;
grant select on public.expense_capture_analyses to authenticated;
grant all on public.expense_capture_analyses to service_role;
create policy capture_analysis_read_self on public.expense_capture_analyses for select to authenticated using(user_id=auth.uid());
create function public.begin_expense_capture_analysis_v1(p_request_id uuid,p_image_hash text)
returns jsonb language plpgsql volatile security definer set search_path='' as $fn$
declare v_user uuid:=auth.uid(); v_row public.expense_capture_analyses%rowtype;
begin
    if v_user is null then raise exception using errcode='42501',message='Authentication required'; end if;
    if p_request_id is null or p_image_hash is null or p_image_hash !~ '^[a-f0-9]{64}$' then
        return jsonb_build_object('status','INVALID');
    end if;
    perform woorisseum_private.lock_users(array[v_user]);
    -- 재시도용 결과는 24시간 보관한다. 이미지 원본은 DB에 저장하지 않는다.
    delete from public.expense_capture_analyses where user_id=v_user and created_at<clock_timestamp()-interval '24 hours';
    select * into v_row from public.expense_capture_analyses where user_id=v_user and request_id=p_request_id;
    if found then
        if v_row.image_hash<>p_image_hash then return jsonb_build_object('status','INVALID'); end if;
        if v_row.status='RUNNING' and v_row.created_at<clock_timestamp()-interval '3 minutes' then
            update public.expense_capture_analyses set status='FAILED',result=null where user_id=v_user and request_id=p_request_id;
            return jsonb_build_object('status','FAILED');
        end if;
        return jsonb_build_object('status',v_row.status,'result',v_row.result);
    end if;
    if (select count(*) from public.expense_capture_analyses where user_id=v_user)>=20 then
        return jsonb_build_object('status','LIMIT');
    end if;
    insert into public.expense_capture_analyses(user_id,request_id,image_hash) values(v_user,p_request_id,p_image_hash);
    return jsonb_build_object('status','START');
end;
$fn$;
revoke all on function public.begin_expense_capture_analysis_v1(uuid,text) from public,anon,authenticated;
grant execute on function public.begin_expense_capture_analysis_v1(uuid,text) to authenticated;
commit;
select has_function_privilege('authenticated','public.begin_expense_capture_analysis_v1(uuid,text)','EXECUTE') as authenticated_can_execute,
    has_function_privilege('anon','public.begin_expense_capture_analysis_v1(uuid,text)','EXECUTE') as anon_can_execute;
