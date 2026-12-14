-- 무료 분석 호출량만 기록한다. 카드 약관·사진·분석 결과는 서버 DB에 저장하지 않는다.
begin;
create schema if not exists woorisseum_private;
create table woorisseum_private.card_analysis_daily_usage (
    usage_day date not null,
    subject text not null,
    attempts integer not null check (attempts >= 0),
    primary key (usage_day, subject)
);
alter table woorisseum_private.card_analysis_daily_usage enable row level security;
revoke all on woorisseum_private.card_analysis_daily_usage from public, anon, authenticated;
create function public.reserve_card_analysis_v1()
returns boolean language plpgsql volatile security definer set search_path = '' as $fn$
declare
    v_user uuid := auth.uid();
    v_day date := (clock_timestamp() at time zone 'UTC')::date;
    v_global integer;
    v_personal integer;
begin
    if v_user is null then raise exception using errcode='42501', message='Authentication required'; end if;
    perform pg_catalog.pg_advisory_xact_lock(pg_catalog.hashtextextended('woorisseum.cardterms.daily', 0));
    delete from woorisseum_private.card_analysis_daily_usage where usage_day < v_day - 30;
    select attempts into v_global from woorisseum_private.card_analysis_daily_usage where usage_day = v_day and subject = 'global';
    select attempts into v_personal from woorisseum_private.card_analysis_daily_usage where usage_day = v_day and subject = v_user::text;
    if coalesce(v_global, 0) >= 20 or coalesce(v_personal, 0) >= 5 then return false; end if;
    insert into woorisseum_private.card_analysis_daily_usage(usage_day, subject, attempts) values(v_day, 'global', 1), (v_day, v_user::text, 1)
    on conflict(usage_day, subject) do update set attempts = woorisseum_private.card_analysis_daily_usage.attempts + 1;
    return true;
end;
$fn$;
revoke all on function public.reserve_card_analysis_v1() from public, anon, authenticated;
grant execute on function public.reserve_card_analysis_v1() to authenticated;
commit;
select has_function_privilege('authenticated', 'public.reserve_card_analysis_v1()', 'EXECUTE') as authenticated_can_execute,
       has_function_privilege('anon', 'public.reserve_card_analysis_v1()', 'EXECUTE') as anon_can_execute;
