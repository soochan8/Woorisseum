-- 공용 장보기 1차 적용 후 SQL Editor에서 실행하는 읽기 전용 점검이다.
-- Role=postgres. 사용자 데이터·스키마·권한을 변경하지 않는다.
-- 1) 세 행 모두 true / true / false / false여야 한다.
select c.relname as table_name, c.relrowsecurity as rls_enabled,
    has_table_privilege('authenticated', c.oid, 'SELECT') as authenticated_can_read,
    has_table_privilege('authenticated', c.oid, 'INSERT,UPDATE,DELETE,TRUNCATE') as authenticated_can_write,
    has_table_privilege('anon', c.oid, 'SELECT,INSERT,UPDATE,DELETE,TRUNCATE') as anon_has_access
from pg_catalog.pg_class c
join pg_catalog.pg_namespace n on n.oid = c.relnamespace
where n.nspname = 'public' and c.relkind = 'r'
  and c.relname in ('shopping_lists', 'shopping_categories', 'shopping_items')
order by c.relname;

-- 2) 세 행 모두 SELECT / {authenticated}. 현재 공간 ID 조건을 확인한다.
select tablename, policyname, cmd, roles, qual
from pg_catalog.pg_policies
where schemaname = 'public' and tablename in ('shopping_lists', 'shopping_categories', 'shopping_items')
order by tablename, policyname;

-- 3) 물품의 (household_id, category_id)가 같은 공간의 분류를 참조해야 한다.
select c.relname as table_name, k.conname as constraint_name, pg_get_constraintdef(k.oid) as definition
from pg_catalog.pg_constraint k
join pg_catalog.pg_class c on c.oid = k.conrelid
join pg_catalog.pg_namespace n on n.oid = c.relnamespace
where n.nspname = 'public' and c.relname in ('shopping_lists', 'shopping_categories', 'shopping_items')
  and k.contype in ('p', 'f', 'u')
order by c.relname, k.conname;

-- 4) stamp / no_hard_delete가 각 테이블에 하나씩, enabled=O로 총 여섯 행이어야 한다.
select c.relname as table_name, t.tgname as trigger_name, t.tgenabled as enabled
from pg_catalog.pg_trigger t
join pg_catalog.pg_class c on c.oid = t.tgrelid
join pg_catalog.pg_namespace n on n.oid = c.relnamespace
where n.nspname = 'public' and c.relname in ('shopping_lists', 'shopping_categories', 'shopping_items')
  and not t.tgisinternal
order by c.relname, t.tgname;

-- 5) 다섯 함수 모두 앱 역할 실행 권한이 없어야 한다.
select p.proname as function_name,
    has_function_privilege('authenticated', p.oid, 'EXECUTE') as authenticated_can_execute,
    has_function_privilege('anon', p.oid, 'EXECUTE') as anon_can_execute
from pg_catalog.pg_proc p
join pg_catalog.pg_namespace n on n.oid = p.pronamespace
where n.nspname = 'woorisseum_private'
  and p.proname in ('shopping_trim', 'stamp_shopping_list', 'stamp_shopping_category',
      'stamp_shopping_item', 'reject_shopping_hard_delete')
order by p.proname;
