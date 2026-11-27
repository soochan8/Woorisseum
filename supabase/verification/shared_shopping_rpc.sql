-- 공용 장보기 2차 적용 후 읽기 전용 점검. Role=postgres.
-- 사용자 ID·키·초대 코드를 넣지 않으며 데이터·권한을 변경하지 않는다.

-- 1) 공개 함수 10행: security_definer=true, authenticated=true, anon=false.
-- get_shared_shopping_list_v1의 volatility는 s, 쓰기 함수는 v여야 한다.
select p.proname as function_name, pg_get_function_identity_arguments(p.oid) as arguments,
    p.prosecdef as security_definer, p.provolatile as volatility, p.proconfig as settings,
    has_function_privilege('authenticated',p.oid,'EXECUTE') as authenticated_can_execute,
    has_function_privilege('anon',p.oid,'EXECUTE') as anon_can_execute
from pg_catalog.pg_proc p join pg_catalog.pg_namespace n on n.oid=p.pronamespace
where n.nspname='public' and p.proname in (
    'get_shared_shopping_list_v1','initialize_shared_shopping_v1','add_shared_shopping_item_v1',
    'update_shared_shopping_item_v1','set_shared_shopping_purchased_v1','delete_shared_shopping_item_v1',
    'add_shared_shopping_category_v1','rename_shared_shopping_category_v1',
    'delete_shared_shopping_category_v1','move_shared_shopping_category_v1')
order by p.proname;

-- 2) 내부 함수 4행: 앱 역할 실행 권한 모두 false.
select p.proname as function_name,
    has_function_privilege('authenticated',p.oid,'EXECUTE') as authenticated_can_execute,
    has_function_privilege('anon',p.oid,'EXECUTE') as anon_can_execute
from pg_catalog.pg_proc p join pg_catalog.pg_namespace n on n.oid=p.pronamespace
where n.nspname='woorisseum_private' and p.proname in (
    'shopping_failure','shopping_item_json','shopping_category_json','shopping_command')
order by p.proname;

-- 3) 영수증 테이블: rls_enabled=true, 모든 앱 접근 권한 false.
select c.relname as table_name, c.relrowsecurity as rls_enabled,
    has_table_privilege('authenticated',c.oid,'SELECT,INSERT,UPDATE,DELETE,TRUNCATE') as authenticated_has_access,
    has_table_privilege('anon',c.oid,'SELECT,INSERT,UPDATE,DELETE,TRUNCATE') as anon_has_access
from pg_catalog.pg_class c join pg_catalog.pg_namespace n on n.oid=c.relnamespace
where n.nspname='woorisseum_private' and c.relname='shopping_requests';

-- 4) 앱 직접 쓰기 권한은 여전히 false, SELECT는 true여야 한다.
select c.relname as table_name,
    has_table_privilege('authenticated',c.oid,'SELECT') as authenticated_can_read,
    has_table_privilege('authenticated',c.oid,'INSERT,UPDATE,DELETE,TRUNCATE') as authenticated_can_write,
    has_table_privilege('anon',c.oid,'SELECT,INSERT,UPDATE,DELETE,TRUNCATE') as anon_has_access
from pg_catalog.pg_class c join pg_catalog.pg_namespace n on n.oid=c.relnamespace
where n.nspname='public' and c.relname in ('shopping_lists','shopping_categories','shopping_items')
order by c.relname;
