-- 공용 장보기 3차: 목록 버전 변경만 Realtime으로 발행한다.
-- 1·2차 적용한 같은 Supabase 프로젝트 SQL Editor, Role=postgres에서 전체 실행.
-- 사용자 기록·RLS·쓰기 권한·앱의 개인 목록은 변경하지 않는다.
begin;
do $publication$
begin
    if current_user <> 'postgres' then raise exception 'Run as postgres in Supabase SQL Editor'; end if;
    if to_regclass('public.shopping_lists') is null
       or to_regprocedure('public.get_shared_shopping_list_v1(uuid)') is null then
        raise exception 'Apply shared shopping schema and RPC migrations first';
    end if;
    if not exists(select 1 from pg_catalog.pg_publication where pubname='supabase_realtime') then
        raise exception 'Supabase realtime publication is missing';
    end if;
    if not exists(select 1 from pg_catalog.pg_publication where pubname='supabase_realtime' and puballtables)
       and not exists(select 1 from pg_catalog.pg_publication_tables
           where pubname='supabase_realtime' and schemaname='public' and tablename='shopping_lists') then
        alter publication supabase_realtime add table public.shopping_lists;
    end if;
end;
$publication$;
commit;

-- supabase_realtime / public / shopping_lists 한 행이 보이면 적용 완료다.
select pubname,schemaname,tablename from pg_catalog.pg_publication_tables
where pubname='supabase_realtime' and schemaname='public' and tablename='shopping_lists';
