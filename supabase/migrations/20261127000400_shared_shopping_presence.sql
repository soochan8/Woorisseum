-- 공용 장보기 4차: 같은 공유 공간 구성원에게만 임시 접속·편집 위치를 허용한다.
-- SQL Editor 새 Query / Role=postgres에서 전체 실행. 사용자 기록은 변경하지 않는다.
begin;
do $preflight$
begin
    if current_user <> 'postgres' then raise exception 'Run as postgres'; end if;
    if to_regprocedure('woorisseum_private.current_household_id()') is null
       or to_regclass('public.shopping_lists') is null then
        raise exception 'Apply household and shared shopping migrations first';
    end if;
    if not exists(select 1 from pg_class c join pg_namespace n on n.oid=c.relnamespace
        where n.nspname='realtime' and c.relname='messages' and c.relrowsecurity) then
        raise exception 'Realtime messages RLS must already be enabled';
    end if;
end;
$preflight$;

-- Presence 데이터는 업무 테이블에 저장하지 않는다. 채널 가입·송신 권한만 검사한다.
-- UUID를 입력에서 캐스팅하지 않아 임의 topic에서도 정책 평가가 예외를 내지 않는다.
create policy shopping_presence_read on realtime.messages for select to authenticated
    using (extension = 'presence' and (select realtime.topic()) =
        'shopping-presence:' || (select woorisseum_private.current_household_id())::text);
create policy shopping_presence_write on realtime.messages for insert to authenticated
    with check (extension = 'presence' and (select realtime.topic()) =
        'shopping-presence:' || (select woorisseum_private.current_household_id())::text);
commit;

select policyname, cmd from pg_policies where schemaname='realtime' and tablename='messages'
    and policyname in ('shopping_presence_read','shopping_presence_write') order by policyname;
