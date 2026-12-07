-- Listen (docs/listen.md): consent, server switch, visibility, modes and paging.
-- Consent is opt-out (L4, owner decision 2026-12-07): a creator with no listen_preferences
-- row is included; include_posts = false or videos.listen_excluded takes posts out;
-- play-alongs are never tracks.
-- Each `-- case:<id>` matches a visibility_cases id in shared/listen/contract.json
-- (the iOS and Android contract tests check that every id appears here).
begin;
select plan(117);

create function pg_temp.act_as(uid uuid) returns void language sql as $$
  select set_config('request.jwt.claims', json_build_object('sub', uid, 'role', 'authenticated')::text, true);
  set local role authenticated;
$$;
create function pg_temp.as_anon() returns void language sql as $$
  select set_config('request.jwt.claims', '{"role":"anon"}', true);
  set local role anon;
$$;
create function pg_temp.as_admin_db() returns void language sql as $$
  select set_config('request.jwt.claims', '', true);
  reset role;
$$;

-- Is a video listed for the current caller (iOS 1.0.3, Latest, or creator mode)?
create function pg_temp.listed(p_video uuid, p_creator uuid default null) returns boolean language sql as $$
  select exists (select 1 from public.listen_tracks('ios', '1.0.3', case when p_creator is null then 'latest' else 'creator' end,
                                                     p_creator, p_limit => 30) t where t.id = p_video)
$$;

-- Every page of a list, following the keyset cursor from each page's last row.
create function pg_temp.paged(p_mode text, p_creator uuid, p_size int) returns uuid[] language plpgsql as $$
declare
  ids uuid[] := '{}';
  r record;
  n int;
  pages int := 0;
  last_likes int;
  last_at timestamptz;
  last_id uuid;
begin
  loop
    n := 0;
    for r in select * from public.listen_tracks('ios', '1.0.3', p_mode, p_creator,
                                                 case when p_mode = 'top' then last_likes end,
                                                 last_at, last_id, p_size) loop
      ids := ids || r.id;
      n := n + 1;
      last_likes := r.like_count;
      last_at := r.created_at;
      last_id := r.id;
    end loop;
    pages := pages + 1;
    exit when n < p_size or pages > 20;
  end loop;
  return ids;
end
$$;

-- ------------------------------------------------------------------ people
-- "no row" = never opened the Listen settings, so included by default.
-- c...01 alice  row, include_posts on  c...06 fay    no row, no username
-- c...02 bob    viewer (no row)        c...07 hana   no row; bob blocks her
-- c...03 cara   no row                 c...08 ivy    no row; she blocks bob
-- c...04 dan    row, opted out (off)   c...09 gus    no row; bob follows him
-- c...05 eve    row on, then banned    c...10 kim    row on (account deleted)
-- c...0a admin                         c...11 max    default row (bulk posts for limits)
insert into auth.users (id, email) values
  ('c0000000-0000-4000-8000-000000000001', 'alice@test.dev'),
  ('c0000000-0000-4000-8000-000000000002', 'bob@test.dev'),
  ('c0000000-0000-4000-8000-000000000003', 'cara@test.dev'),
  ('c0000000-0000-4000-8000-000000000004', 'dan@test.dev'),
  ('c0000000-0000-4000-8000-000000000005', 'eve@test.dev'),
  ('c0000000-0000-4000-8000-000000000006', 'fay@test.dev'),
  ('c0000000-0000-4000-8000-000000000007', 'hana@test.dev'),
  ('c0000000-0000-4000-8000-000000000008', 'ivy@test.dev'),
  ('c0000000-0000-4000-8000-000000000009', 'gus@test.dev'),
  ('c0000000-0000-4000-8000-00000000000a', 'admin@test.dev'),
  ('c0000000-0000-4000-8000-000000000010', 'kim@test.dev'),
  ('c0000000-0000-4000-8000-000000000011', 'max@test.dev');
update public.profiles p set username = u.name
  from (values ('c0000000-0000-4000-8000-000000000001'::uuid, 'alice'),
               ('c0000000-0000-4000-8000-000000000002'::uuid, 'bob'),
               ('c0000000-0000-4000-8000-000000000003'::uuid, 'cara'),
               ('c0000000-0000-4000-8000-000000000004'::uuid, 'dan'),
               ('c0000000-0000-4000-8000-000000000005'::uuid, 'eve'),
               ('c0000000-0000-4000-8000-000000000007'::uuid, 'hana'),
               ('c0000000-0000-4000-8000-000000000008'::uuid, 'ivy'),
               ('c0000000-0000-4000-8000-000000000009'::uuid, 'gus'),
               ('c0000000-0000-4000-8000-00000000000a'::uuid, 'admin'),
               ('c0000000-0000-4000-8000-000000000010'::uuid, 'kim'),
               ('c0000000-0000-4000-8000-000000000011'::uuid, 'max')) u(id, name)
 where p.id = u.id;
insert into moderation_internal.admins (user_id, note) values ('c0000000-0000-4000-8000-00000000000a', 'listen test');

-- The server switch is on for every platform and version unless a test says otherwise.
truncate public.app_config restart identity;
insert into public.app_config (key, value) values ('listen.enabled', 'true');

-- ------------------------------------------------------------------ schema and grants
select col_not_null('public', 'videos', 'listen_excluded', 'videos.listen_excluded is NOT NULL');
select col_default_is('public', 'videos', 'listen_excluded', 'false', 'videos.listen_excluded defaults to false');
select col_default_is('public', 'listen_preferences', 'include_posts', 'true',
  'listen_preferences.include_posts defaults to true (opt-out)');
select ok((select p.prosecdef and p.proconfig = array['search_path=""']
             from pg_proc p where p.oid = 'public.listen_creator_included(uuid)'::regprocedure),
  'listen_creator_included stays security definer with an empty search_path');
select ok((select relrowsecurity from pg_class where oid = 'public.listen_preferences'::regclass),
  'listen_preferences has row level security');
select ok(has_column_privilege('authenticated', 'public.videos', 'listen_excluded', 'UPDATE'),
  'owners can be granted listen_excluded updates (the owner policy limits rows)');
select ok(not has_column_privilege('authenticated', 'public.videos', 'hidden', 'UPDATE'),
  'the new grant does not open other video columns');
select ok(not has_column_privilege('authenticated', 'public.listen_preferences', 'user_id', 'INSERT')
          and not has_column_privilege('authenticated', 'public.listen_preferences', 'updated_at', 'UPDATE'),
  'clients write include_posts only');
select ok(has_function_privilege('anon', 'public.listen_tracks(text, text, text, uuid, integer, timestamptz, uuid, integer)', 'EXECUTE')
          and has_function_privilege('authenticated', 'public.listen_tracks(text, text, text, uuid, integer, timestamptz, uuid, integer)', 'EXECUTE'),
  'listen_tracks is callable by anon and signed-in users');
select ok(has_function_privilege('anon', 'public.listen_enabled_for(text, text)', 'EXECUTE')
          and has_function_privilege('authenticated', 'public.listen_enabled_for(text, text)', 'EXECUTE'),
  'listen_enabled_for is callable by anon and signed-in users');
select ok(has_function_privilege('anon', 'public.listen_creator_included(uuid)', 'EXECUTE')
          and has_function_privilege('authenticated', 'public.listen_creator_included(uuid)', 'EXECUTE'),
  'listen_creator_included is callable by anon and signed-in users');
select ok(not has_function_privilege('anon', 'public.listen_touch_preferences()', 'EXECUTE')
          and not has_function_privilege('authenticated', 'public.listen_touch_preferences()', 'EXECUTE'),
  'the touch trigger function is not callable by clients');
select is(pg_get_function_result('public.listen_tracks(text, text, text, uuid, integer, timestamptz, uuid, integer)'::regprocedure),
  'TABLE(id uuid, user_id uuid, username text, display_name text, avatar_key text, video_key text, thumb_key text, caption text, instrument text, instrument_spec_name text, duration_s real, like_count integer, liked_by_me boolean, created_at timestamp with time zone)',
  'listen_tracks result shape is pinned (shared/listen/contract.json rpc.columns)');
select is(pg_get_function_arguments('public.listen_tracks(text, text, text, uuid, integer, timestamptz, uuid, integer)'::regprocedure),
  'p_platform text, p_app_version text, p_mode text, p_creator uuid DEFAULT NULL::uuid, p_after_likes integer DEFAULT NULL::integer, p_after_created_at timestamp with time zone DEFAULT NULL::timestamp with time zone, p_after_id uuid DEFAULT NULL::uuid, p_limit integer DEFAULT 20',
  'listen_tracks parameters are pinned (shared/listen/contract.json rpc.params)');

-- ------------------------------------------------------------------ account preferences
select pg_temp.as_anon();
select throws_ok($$ select * from public.listen_preferences $$, '42501', null, 'anon cannot read listen preferences');
select throws_ok($$ insert into public.listen_preferences (include_posts) values (true) $$, '42501', null,
  'anon cannot write listen preferences');
select pg_temp.as_admin_db();

select pg_temp.act_as('c0000000-0000-4000-8000-000000000001');
select lives_ok($$ insert into public.listen_preferences (include_posts) values (false)
                   on conflict (user_id) do update set include_posts = excluded.include_posts $$,
  'owner upserts with only include_posts (first time)');
select lives_ok($$ insert into public.listen_preferences (include_posts) values (true)
                   on conflict (user_id) do update set include_posts = excluded.include_posts $$,
  'owner upserts with only include_posts (again)');
select is((select include_posts from public.listen_preferences), true, 'the owner reads their own setting');
select throws_ok($$ insert into public.listen_preferences (user_id, include_posts)
                    values ('c0000000-0000-4000-8000-000000000003', true) $$,
  '42501', null, 'an insert with a forged user_id is rejected');
select throws_ok($$ update public.listen_preferences set updated_at = now() - interval '1 day' $$,
  '42501', null, 'clients cannot write updated_at');
select pg_temp.as_admin_db();

update public.listen_preferences set updated_at = '2000-01-01' where user_id = 'c0000000-0000-4000-8000-000000000001';
select pg_temp.act_as('c0000000-0000-4000-8000-000000000001');
update public.listen_preferences set include_posts = true;
select pg_temp.as_admin_db();
select ok((select updated_at > '2000-01-01' from public.listen_preferences where user_id = 'c0000000-0000-4000-8000-000000000001'),
  'an update touches updated_at');

select pg_temp.act_as('c0000000-0000-4000-8000-000000000002');
select is((select count(*)::int from public.listen_preferences), 0, 'another user cannot read alice''s row');
update public.listen_preferences set include_posts = false where user_id = 'c0000000-0000-4000-8000-000000000001';
select pg_temp.as_admin_db();
select is((select include_posts from public.listen_preferences where user_id = 'c0000000-0000-4000-8000-000000000001'), true,
  'another user cannot change alice''s row');

-- A first save that sends no value gets the column default: included.
select pg_temp.act_as('c0000000-0000-4000-8000-000000000011');
select lives_ok($$ insert into public.listen_preferences (include_posts) values (default) $$,
  'owner creates a row without choosing a value');
select is((select include_posts from public.listen_preferences), true, 'a new row defaults to included');
select pg_temp.as_admin_db();

-- Dan opts out for all his posts with the settings toggle's upsert.
select pg_temp.act_as('c0000000-0000-4000-8000-000000000004');
select lives_ok($$ insert into public.listen_preferences (include_posts) values (false)
                   on conflict (user_id) do update set include_posts = excluded.include_posts $$,
  'a creator with no row opts out with the settings upsert');
select pg_temp.as_admin_db();

-- Explicit rows written before the opt-out migration keep their value.
insert into public.listen_preferences (user_id, include_posts) values
  ('c0000000-0000-4000-8000-000000000005', true),
  ('c0000000-0000-4000-8000-000000000010', true);

select is(public.listen_creator_included('c0000000-0000-4000-8000-000000000001'), true, 'include_posts on: included');
select is(public.listen_creator_included('c0000000-0000-4000-8000-000000000003'), true, 'no row means included (opt-out default)');
select is(public.listen_creator_included('c0000000-0000-4000-8000-000000000004'), false, 'include_posts off (opted out) means not included');
select is((select count(*)::int from public.listen_preferences
            where user_id in ('c0000000-0000-4000-8000-000000000003', 'c0000000-0000-4000-8000-000000000009')), 0,
  'cara and gus have no preferences row');

-- ------------------------------------------------------------------ posts
-- d...NN; created_at is fixed so the orderings below are exact.
insert into public.videos (id, user_id, video_key, thumb_key, caption, duration_s, created_at, backing_enabled)
select v.id, v.user_id, 'videos/' || v.user_id || '/' || v.id || '.mp4', 'thumbs/' || v.user_id || '/' || v.id || '.jpg',
       v.caption, 30, now() - v.age, coalesce(v.backing, false)
  from (values
    ('d0000000-0000-4000-8000-000000000001'::uuid, 'c0000000-0000-4000-8000-000000000001'::uuid, 'alice one',     interval '1 hour',    null::boolean),
    ('d0000000-0000-4000-8000-000000000002',       'c0000000-0000-4000-8000-000000000003',       'cara',          interval '1 hour',    null),
    ('d0000000-0000-4000-8000-000000000003',       'c0000000-0000-4000-8000-000000000004',       'dan',           interval '1 hour',    null),
    ('d0000000-0000-4000-8000-000000000004',       'c0000000-0000-4000-8000-000000000001',       'alice excluded', interval '1 hour',   null),
    ('d0000000-0000-4000-8000-000000000005',       'c0000000-0000-4000-8000-000000000001',       'alice backing', interval '2 hours',   true),
    ('d0000000-0000-4000-8000-000000000007',       'c0000000-0000-4000-8000-000000000001',       'alice hidden',  interval '1 hour',    null),
    ('d0000000-0000-4000-8000-000000000008',       'c0000000-0000-4000-8000-000000000001',       'alice deleting', interval '1 hour',   null),
    ('d0000000-0000-4000-8000-000000000009',       'c0000000-0000-4000-8000-000000000005',       'eve',           interval '1 hour',    null),
    ('d0000000-0000-4000-8000-000000000010',       'c0000000-0000-4000-8000-000000000007',       'hana',          interval '1 hour',    null),
    ('d0000000-0000-4000-8000-000000000011',       'c0000000-0000-4000-8000-000000000008',       'ivy',           interval '1 hour',    null),
    ('d0000000-0000-4000-8000-000000000012',       'c0000000-0000-4000-8000-000000000001',       'alice reported', interval '1 hour',   null),
    ('d0000000-0000-4000-8000-000000000013',       'c0000000-0000-4000-8000-000000000006',       'fay',           interval '1 hour',    null),
    ('d0000000-0000-4000-8000-000000000015',       'c0000000-0000-4000-8000-000000000010',       'kim',           interval '1 hour',    null),
    ('d0000000-0000-4000-8000-000000000016',       'c0000000-0000-4000-8000-000000000001',       'alice old',     interval '31 days',   null),
    ('d0000000-0000-4000-8000-000000000017',       'c0000000-0000-4000-8000-000000000001',       'alice three',   interval '3 hours',   null),
    ('d0000000-0000-4000-8000-000000000018',       'c0000000-0000-4000-8000-000000000001',       'alice four',    interval '4 hours',   null),
    ('d0000000-0000-4000-8000-000000000020',       'c0000000-0000-4000-8000-000000000009',       'gus one',       interval '90 minutes', null),
    ('d0000000-0000-4000-8000-000000000021',       'c0000000-0000-4000-8000-000000000009',       'gus tie',       interval '3 hours',   null),
    ('d0000000-0000-4000-8000-000000000022',       'c0000000-0000-4000-8000-000000000009',       'gus six',       interval '6 hours',   null)
  ) v(id, user_id, caption, age, backing);
-- Gus plays along with alice's backing (the publish path marks it is_play_along).
insert into public.videos (id, user_id, video_key, thumb_key, caption, source_video_id, created_at)
values ('d0000000-0000-4000-8000-000000000006', 'c0000000-0000-4000-8000-000000000009',
        'videos/c0000000-0000-4000-8000-000000000009/pa.mp4', 'thumbs/c0000000-0000-4000-8000-000000000009/pa.jpg',
        'gus play-along', 'd0000000-0000-4000-8000-000000000005', now() - interval '1 hour');
-- Likes as the like trigger would count them; ties check the created_at and id tie-breaks.
update public.videos v set like_count = l.likes
  from (values ('d0000000-0000-4000-8000-000000000001'::uuid, 5), ('d0000000-0000-4000-8000-000000000005', 2),
               ('d0000000-0000-4000-8000-000000000016', 9), ('d0000000-0000-4000-8000-000000000017', 5),
               ('d0000000-0000-4000-8000-000000000018', 0), ('d0000000-0000-4000-8000-000000000020', 7),
               ('d0000000-0000-4000-8000-000000000021', 5), ('d0000000-0000-4000-8000-000000000022', 1)) l(id, likes)
 where v.id = l.id;
-- Gus's tie post shares alice three's timestamp exactly.
update public.videos set created_at = (select created_at from public.videos where id = 'd0000000-0000-4000-8000-000000000017')
 where id = 'd0000000-0000-4000-8000-000000000021';
update public.videos set hidden = true where id = 'd0000000-0000-4000-8000-000000000007';
insert into public.blocks (blocker_id, blocked_id) values
  ('c0000000-0000-4000-8000-000000000002', 'c0000000-0000-4000-8000-000000000007'),
  ('c0000000-0000-4000-8000-000000000008', 'c0000000-0000-4000-8000-000000000002');
insert into public.reports (reporter_id, video_id, reason)
values ('c0000000-0000-4000-8000-000000000002', 'd0000000-0000-4000-8000-000000000012', 'spam');
insert into public.follows (follower_id, followee_id) values ('c0000000-0000-4000-8000-000000000002', 'c0000000-0000-4000-8000-000000000009');
-- A reservation that never published.
insert into public.pending_video_uploads (id, user_id, video_bytes, thumb_bytes)
values ('d0000000-0000-4000-8000-000000000014', 'c0000000-0000-4000-8000-000000000001', 100, 20);

select is((select count(*)::int from public.videos where listen_excluded), 0, 'existing posts read listen_excluded = false');
select is((select is_play_along from public.videos where id = 'd0000000-0000-4000-8000-000000000006'), true,
  'the play-along fixture is a play-along');

-- ------------------------------------------------------------------ owner edits
select pg_temp.act_as('c0000000-0000-4000-8000-000000000001');
update public.videos set listen_excluded = true where id = 'd0000000-0000-4000-8000-000000000004';
select is((select listen_excluded from public.videos where id = 'd0000000-0000-4000-8000-000000000004'), true,
  'the owner can leave their own post out of Listen');
select throws_ok($$ update public.videos set hidden = false where id = 'd0000000-0000-4000-8000-000000000007' $$,
  '42501', null, 'owners still cannot unhide posts');
select throws_ok($$ update public.videos set like_count = 99 where id = 'd0000000-0000-4000-8000-000000000001' $$,
  '42501', null, 'owners still cannot edit counters');
select pg_temp.act_as('c0000000-0000-4000-8000-000000000002');
update public.videos set listen_excluded = true where id = 'd0000000-0000-4000-8000-000000000001';
select pg_temp.as_admin_db();
select is((select listen_excluded from public.videos where id = 'd0000000-0000-4000-8000-000000000001'), false,
  'another user''s update changes no rows');

-- Ban eve through the real moderation path (it hides her posts).
select pg_temp.act_as('c0000000-0000-4000-8000-00000000000a');
select public.moderation_ban_user('c0000000-0000-4000-8000-000000000005', 'listen test');
select pg_temp.as_admin_db();

-- ------------------------------------------------------------------ visibility (viewer: bob)
select pg_temp.act_as('c0000000-0000-4000-8000-000000000002');
-- case:public_included
select ok(pg_temp.listed('d0000000-0000-4000-8000-000000000001'), 'public_included: a public post is a track');
-- case:creator_no_row_included
select ok(pg_temp.listed('d0000000-0000-4000-8000-000000000002'), 'creator_no_row_included: no preferences row means included');
-- case:creator_opted_out_excluded
select ok(not pg_temp.listed('d0000000-0000-4000-8000-000000000003'), 'creator_opted_out_excluded: include_posts off');
-- case:post_excluded
select ok(not pg_temp.listed('d0000000-0000-4000-8000-000000000004'), 'post_excluded: the owner left the post out');
select ok(pg_temp.listed('d0000000-0000-4000-8000-000000000001'),
  'post_excluded: leaving one post out keeps the creator''s other posts');
-- case:play_along_excluded
select ok(not pg_temp.listed('d0000000-0000-4000-8000-000000000006'),
  'play_along_excluded: play-alongs are never tracks, even from a creator with no row');
-- case:hidden_excluded
select ok(not pg_temp.listed('d0000000-0000-4000-8000-000000000007'), 'hidden_excluded: hidden posts are not tracks');
-- case:banned_excluded
select ok(not pg_temp.listed('d0000000-0000-4000-8000-000000000009'), 'banned_excluded: a banned creator''s posts are not tracks');
-- case:blocked_by_viewer_excluded
select ok(not pg_temp.listed('d0000000-0000-4000-8000-000000000010'), 'blocked_by_viewer_excluded: the viewer blocked the creator');
-- case:blocked_viewer_excluded
select ok(not pg_temp.listed('d0000000-0000-4000-8000-000000000011'), 'blocked_viewer_excluded: the creator blocked the viewer');
-- case:reported_by_me_excluded
select ok(not pg_temp.listed('d0000000-0000-4000-8000-000000000012'), 'reported_by_me_excluded: the viewer reported the post');
-- case:no_username_excluded
select ok(not pg_temp.listed('d0000000-0000-4000-8000-000000000013'), 'no_username_excluded: creators without a username are not listed');
-- case:pending_upload_absent
select ok(not pg_temp.listed('d0000000-0000-4000-8000-000000000014'), 'pending_upload_absent: an unpublished upload is not a track');
select pg_temp.as_admin_db();

select pg_temp.as_anon();
select ok(pg_temp.listed('d0000000-0000-4000-8000-000000000012'), 'a post reported by someone else stays listed for anon');
select pg_temp.as_admin_db();

-- case:owner_hidden_excluded
-- delete-video hides the post first; even its owner no longer gets it as a track.
update public.videos set hidden = true where id = 'd0000000-0000-4000-8000-000000000008';
select pg_temp.act_as('c0000000-0000-4000-8000-000000000001');
select ok(not pg_temp.listed('d0000000-0000-4000-8000-000000000008', 'c0000000-0000-4000-8000-000000000001'),
  'owner_hidden_excluded: a post its owner is deleting (hidden) is not a track, even for the owner');
select pg_temp.as_admin_db();

-- case:deleted_absent
select pg_temp.as_anon();
select ok(pg_temp.listed('d0000000-0000-4000-8000-000000000015'), 'deleted_absent (before): kim''s post is a track');
select pg_temp.as_admin_db();
delete from public.videos where id = 'd0000000-0000-4000-8000-000000000015';
select pg_temp.as_anon();
select ok(not pg_temp.listed('d0000000-0000-4000-8000-000000000015'), 'deleted_absent: a deleted post is gone from Listen');
select pg_temp.as_admin_db();
delete from auth.users where id = 'c0000000-0000-4000-8000-000000000010';
select is((select count(*)::int from public.listen_preferences where user_id = 'c0000000-0000-4000-8000-000000000010'), 0,
  'deleted_absent: deleting an account deletes its listen preferences');

-- Opting out (gus had no row) removes every post at once; opting back in restores them.
select pg_temp.act_as('c0000000-0000-4000-8000-000000000009');
select lives_ok($$ insert into public.listen_preferences (include_posts) values (false)
                   on conflict (user_id) do update set include_posts = excluded.include_posts $$,
  'gus opts out from the settings toggle');
select pg_temp.act_as('c0000000-0000-4000-8000-000000000002');
select ok(not pg_temp.listed('d0000000-0000-4000-8000-000000000020'), 'opting out removes the creator''s posts');
select is(array(select id from public.listen_tracks('ios', '1.0.3', 'creator', 'c0000000-0000-4000-8000-000000000009', p_limit => 30)),
  '{}'::uuid[], 'opting out removes all of them, old and new');
select pg_temp.act_as('c0000000-0000-4000-8000-000000000009');
update public.listen_preferences set include_posts = true;
select pg_temp.act_as('c0000000-0000-4000-8000-000000000002');
select ok(pg_temp.listed('d0000000-0000-4000-8000-000000000020'), 'turning the setting back on restores the posts');
select pg_temp.as_admin_db();
-- Back to no row, as in the fixture.
delete from public.listen_preferences where user_id = 'c0000000-0000-4000-8000-000000000009';

-- ------------------------------------------------------------------ modes (viewer: bob)
select pg_temp.act_as('c0000000-0000-4000-8000-000000000002');
select is(array(select id from public.listen_tracks('ios', '1.0.3', 'latest', p_limit => 30)),
  array['d0000000-0000-4000-8000-000000000002', 'd0000000-0000-4000-8000-000000000001',
        'd0000000-0000-4000-8000-000000000020',
        'd0000000-0000-4000-8000-000000000005', 'd0000000-0000-4000-8000-000000000021',
        'd0000000-0000-4000-8000-000000000017', 'd0000000-0000-4000-8000-000000000018',
        'd0000000-0000-4000-8000-000000000022', 'd0000000-0000-4000-8000-000000000016']::uuid[],
  'Latest: newest first, id breaks ties, every visible post not opted out');
select is(array(select id from public.listen_tracks('ios', '1.0.3', 'top', p_limit => 30)),
  array['d0000000-0000-4000-8000-000000000020', 'd0000000-0000-4000-8000-000000000001',
        'd0000000-0000-4000-8000-000000000021', 'd0000000-0000-4000-8000-000000000017',
        'd0000000-0000-4000-8000-000000000005', 'd0000000-0000-4000-8000-000000000022',
        'd0000000-0000-4000-8000-000000000002', 'd0000000-0000-4000-8000-000000000018']::uuid[],
  'Top: last 30 days by likes, then newest, then id');
select ok(not exists (select 1 from public.listen_tracks('ios', '1.0.3', 'top', p_limit => 30)
                       where id = 'd0000000-0000-4000-8000-000000000016'),
  'Top leaves out posts older than 30 days, however liked');
select is(array(select id from public.listen_tracks('ios', '1.0.3', 'following', p_limit => 30)),
  array['d0000000-0000-4000-8000-000000000020', 'd0000000-0000-4000-8000-000000000021',
        'd0000000-0000-4000-8000-000000000022']::uuid[],
  'Following: only people the viewer follows, newest first');
select is(array(select id from public.listen_tracks('ios', '1.0.3', 'creator', 'c0000000-0000-4000-8000-000000000001', p_limit => 30)),
  array['d0000000-0000-4000-8000-000000000001', 'd0000000-0000-4000-8000-000000000005',
        'd0000000-0000-4000-8000-000000000017', 'd0000000-0000-4000-8000-000000000018',
        'd0000000-0000-4000-8000-000000000016']::uuid[],
  'Creator: only that creator, newest first');
select is(array(select id from public.listen_tracks('ios', '1.0.3', 'creator', 'c0000000-0000-4000-8000-000000000003', p_limit => 30)),
  array['d0000000-0000-4000-8000-000000000002']::uuid[], 'Creator: a creator with no preferences row has tracks');
select is(array(select id from public.listen_tracks('ios', '1.0.3', 'creator', 'c0000000-0000-4000-8000-000000000004', p_limit => 30)),
  '{}'::uuid[], 'Creator: a creator who opted out has no tracks');
select results_eq(
  $$ select username, display_name, video_key, caption, duration_s, like_count, liked_by_me
       from public.listen_tracks('ios', '1.0.3', 'creator', 'c0000000-0000-4000-8000-000000000009', p_limit => 1) $$,
  $$ values ('gus'::text, null::text, 'videos/c0000000-0000-4000-8000-000000000009/d0000000-0000-4000-8000-000000000020.mp4'::text,
             'gus one'::text, 30::real, 7, false) $$,
  'rows carry the feed''s columns');

-- Keyset paging: every page joined equals the single list, with no duplicates or gaps.
select is(pg_temp.paged('latest', null, 3),
  array(select id from public.listen_tracks('ios', '1.0.3', 'latest', p_limit => 30)),
  'Latest pages of 3 (three full pages) join to the full list');
select is(pg_temp.paged('top', null, 3),
  array(select id from public.listen_tracks('ios', '1.0.3', 'top', p_limit => 30)),
  'Top pages of 3 (three pages, likes cursor) join to the full list');
select is(pg_temp.paged('following', null, 1),
  array(select id from public.listen_tracks('ios', '1.0.3', 'following', p_limit => 30)),
  'Following pages of 1 (three pages) join to the full list');
select is(pg_temp.paged('creator', 'c0000000-0000-4000-8000-000000000001', 2),
  array(select id from public.listen_tracks('ios', '1.0.3', 'creator', 'c0000000-0000-4000-8000-000000000001', p_limit => 30)),
  'Creator pages of 2 (three pages) join to the full list');
select is(array(select id from public.listen_tracks('ios', '1.0.3', 'top', null, 5,
                  (select created_at from public.videos where id = 'd0000000-0000-4000-8000-000000000021'),
                  'd0000000-0000-4000-8000-000000000021', 2)),
  array['d0000000-0000-4000-8000-000000000017', 'd0000000-0000-4000-8000-000000000005']::uuid[],
  'a Top cursor inside a likes and created_at tie continues by id');
select pg_temp.as_admin_db();

select pg_temp.as_anon();
select is((select count(*)::int from public.listen_tracks('ios', '1.0.3', 'following')), 0, 'Following is empty for anon');
select is((select count(*)::int from public.listen_tracks('android', '1.0.3', 'latest', p_limit => 30)), 12,
  'anon gets Latest on Android too, without bob''s blocks and reports');
select pg_temp.as_admin_db();

-- ------------------------------------------------------------------ bad requests
select pg_temp.as_anon();
select throws_ok($$ select * from public.listen_tracks('web', '1.0.3', 'latest') $$, 'P0001', 'LISTEN_BAD_REQUEST', 'unknown platform');
select throws_ok($$ select * from public.listen_tracks(null, '1.0.3', 'latest') $$, 'P0001', 'LISTEN_BAD_REQUEST', 'missing platform');
select throws_ok($$ select * from public.listen_tracks('ios', '1.0-beta', 'latest') $$, 'P0001', 'LISTEN_BAD_REQUEST', 'invalid app version');
select throws_ok($$ select * from public.listen_tracks('ios', null, 'latest') $$, 'P0001', 'LISTEN_BAD_REQUEST', 'missing app version');
select throws_ok($$ select * from public.listen_tracks('ios', '1.0.3', 'new') $$, 'P0001', 'LISTEN_BAD_REQUEST', 'unknown mode (new)');
select throws_ok($$ select * from public.listen_tracks('ios', '1.0.3', null) $$, 'P0001', 'LISTEN_BAD_REQUEST', 'missing mode');
select throws_ok($$ select * from public.listen_tracks('ios', '1.0.3', 'creator') $$, 'P0001', 'LISTEN_BAD_REQUEST', 'creator mode without a creator');
select throws_ok($$ select * from public.listen_tracks('ios', '1.0.3', 'latest', 'c0000000-0000-4000-8000-000000000001') $$,
  'P0001', 'LISTEN_BAD_REQUEST', 'a creator id in another mode');
select throws_ok($$ select * from public.listen_tracks('ios', '1.0.3', 'latest', p_after_id => 'd0000000-0000-4000-8000-000000000001') $$,
  'P0001', 'LISTEN_BAD_REQUEST', 'p_after_id without p_after_created_at');
select throws_ok($$ select * from public.listen_tracks('ios', '1.0.3', 'latest', p_after_created_at => now()) $$,
  'P0001', 'LISTEN_BAD_REQUEST', 'p_after_created_at without p_after_id');
select throws_ok($$ select * from public.listen_tracks('ios', '1.0.3', 'top', p_after_created_at => now(),
                                                        p_after_id => 'd0000000-0000-4000-8000-000000000001') $$,
  'P0001', 'LISTEN_BAD_REQUEST', 'Top with p_after_id but no p_after_likes');
select throws_ok($$ select * from public.listen_tracks('ios', '1.0.3', 'top', p_after_likes => 3) $$,
  'P0001', 'LISTEN_BAD_REQUEST', 'Top with p_after_likes alone');
select throws_ok($$ select * from public.listen_tracks('ios', '1.0.3', 'latest', p_after_likes => 3, p_after_created_at => now(),
                                                        p_after_id => 'd0000000-0000-4000-8000-000000000001') $$,
  'P0001', 'LISTEN_BAD_REQUEST', 'p_after_likes in a non-top mode');
select pg_temp.as_admin_db();

-- ------------------------------------------------------------------ server switch
-- case:switch_off_refused
delete from public.app_config;
select pg_temp.as_anon();
select throws_ok($$ select * from public.listen_tracks('ios', '1.0.3', 'latest') $$, 'P0001', 'LISTEN_OFF',
  'switch_off_refused: no listen.enabled row refuses');
select is(public.listen_enabled_for('android', '1.0.3'), false, 'no row: off');
select pg_temp.as_admin_db();
select pg_temp.act_as('c0000000-0000-4000-8000-000000000002');
select throws_ok($$ select * from public.listen_tracks('ios', '1.0.3', 'following') $$, 'P0001', 'LISTEN_OFF',
  'signed-in callers are refused too');
select pg_temp.as_admin_db();

insert into public.app_config (key, value, enabled) values ('listen.enabled', 'true', false);
select is(public.listen_enabled_for('ios', '1.0.3'), false, 'a disabled row is ignored');
delete from public.app_config;
insert into public.app_config (key, value) values ('listen.enabled', '"true"');
select is(public.listen_enabled_for('ios', '1.0.3'), false, 'a non-boolean value is ignored');
delete from public.app_config;
insert into public.app_config (key, value) values ('listen.creator_controls', 'true');
select pg_temp.as_anon();
select throws_ok($$ select * from public.listen_tracks('ios', '1.0.3', 'latest') $$, 'P0001', 'LISTEN_OFF',
  'listen.creator_controls alone does not open listen_tracks');
select pg_temp.as_admin_db();

delete from public.app_config;
insert into public.app_config (key, value, platform, priority) values
  ('listen.enabled', 'true', 'all', 0),
  ('listen.enabled', 'false', 'ios', 5);
select is(public.listen_enabled_for('ios', '1.0.3'), false, 'a higher-priority ios=false row beats all=true on iOS');
select is(public.listen_enabled_for('android', '1.0.3'), true, '... but not on Android');
select pg_temp.as_anon();
select lives_ok($$ select * from public.listen_tracks('android', '1.0.3', 'latest') $$, 'Android is served');
select throws_ok($$ select * from public.listen_tracks('ios', '1.0.3', 'latest') $$, 'P0001', 'LISTEN_OFF', 'iOS is refused');
select pg_temp.as_admin_db();

delete from public.app_config;
insert into public.app_config (key, value, rollout_percent) values ('listen.enabled', 'true', 0);
select is(public.listen_enabled_for('ios', '1.0.3'), true, 'rollout_percent is ignored on the server');

delete from public.app_config;
insert into public.app_config (key, value, min_app_version) values ('listen.enabled', 'true', '1.0.4');
select is(public.listen_enabled_for('ios', '1.0.3'), false, 'min_app_version 1.0.4: off for 1.0.3');
select is(public.listen_enabled_for('ios', '1.0.4'), true, 'min_app_version 1.0.4: on for 1.0.4');
select pg_temp.as_anon();
select throws_ok($$ select * from public.listen_tracks('ios', '1.0.3', 'latest') $$, 'P0001', 'LISTEN_OFF',
  'min_app_version 1.0.4: listen_tracks refuses 1.0.3');
select lives_ok($$ select * from public.listen_tracks('ios', '1.0.4', 'latest') $$, 'min_app_version 1.0.4: listen_tracks serves 1.0.4');
select pg_temp.as_admin_db();

delete from public.app_config;
insert into public.app_config (key, value, max_app_version) values ('listen.enabled', 'true', '1.0.3');
select is(public.listen_enabled_for('ios', '1.0.3'), true, 'max_app_version 1.0.3: on for 1.0.3');
select is(public.listen_enabled_for('ios', '1.0.4'), false, 'max_app_version 1.0.3: off for 1.0.4');

delete from public.app_config;
insert into public.app_config (key, value, priority) values
  ('listen.enabled', 'true', 0),
  ('listen.enabled', '"yes"', 9);
select is(public.listen_enabled_for('ios', '1.0.3'), true, 'a wrongly typed higher row is skipped, like on the device');

delete from public.app_config;
insert into public.app_config (key, value) values ('listen.enabled', 'false'), ('listen.enabled', 'true');
select is(public.listen_enabled_for('ios', '1.0.3'), true, 'at equal priority the newest row wins');

-- Bad requests are reported before the switch.
delete from public.app_config;
select pg_temp.as_anon();
select throws_ok($$ select * from public.listen_tracks('ios', '1.0.3', 'new') $$, 'P0001', 'LISTEN_BAD_REQUEST',
  'a bad request is reported even while off');
select pg_temp.as_admin_db();
insert into public.app_config (key, value) values ('listen.enabled', 'true');

-- ------------------------------------------------------------------ limits
insert into public.videos (user_id, video_key, thumb_key, caption, created_at)
select 'c0000000-0000-4000-8000-000000000011', 'videos/c0000000-0000-4000-8000-000000000011/' || n || '.mp4',
       'thumbs/c0000000-0000-4000-8000-000000000011/' || n || '.jpg', 'bulk ' || n, now() - interval '10 days' - n * interval '1 minute'
  from generate_series(1, 35) n;
select pg_temp.as_anon();
select is((select count(*)::int from public.listen_tracks('ios', '1.0.3', 'latest', p_limit => 100)), 30, 'p_limit is clamped to 30');
select is((select count(*)::int from public.listen_tracks('ios', '1.0.3', 'latest', p_limit => 0)), 1, 'p_limit 0 becomes 1');
select is((select count(*)::int from public.listen_tracks('ios', '1.0.3', 'latest', p_limit => -5)), 1, 'a negative p_limit becomes 1');
select is((select count(*)::int from public.listen_tracks('ios', '1.0.3', 'latest')), 20, 'p_limit defaults to 20');
select is((select count(*)::int from public.listen_tracks('ios', '1.0.3', 'latest', p_limit => null)), 20, 'a null p_limit means 20');
select pg_temp.as_admin_db();

-- ------------------------------------------------------------------ publishing is unchanged
-- The screened publish path ignores any listen field a client might send.
insert into public.pending_video_uploads (id, user_id, video_bytes, thumb_bytes, status)
values ('d0000000-0000-4000-8000-000000000030', 'c0000000-0000-4000-8000-000000000001', 100, 20, 'checking');
set local role service_role;
select lives_ok($$ select public.publish_screened_video('d0000000-0000-4000-8000-000000000030',
                     '{"duration_s":10,"caption":"new","listen_excluded":true}') $$,
  'the unchanged publish path still publishes');
reset role;
select is((select listen_excluded from public.videos where id = 'd0000000-0000-4000-8000-000000000030'), false,
  'a published post starts with listen_excluded = false');
select pg_temp.as_anon();
select ok(pg_temp.listed('d0000000-0000-4000-8000-000000000030', 'c0000000-0000-4000-8000-000000000001'),
  'a new post is a track with no extra step');
-- Opting out also covers posts made after the switch was turned off.
update public.listen_preferences set include_posts = false where user_id = 'c0000000-0000-4000-8000-000000000001';
select pg_temp.as_anon();
select ok(not pg_temp.listed('d0000000-0000-4000-8000-000000000030', 'c0000000-0000-4000-8000-000000000001'),
  'a new post by a creator who opted out is not a track');
select pg_temp.as_admin_db();
update public.listen_preferences set include_posts = true where user_id = 'c0000000-0000-4000-8000-000000000001';
select pg_temp.as_admin_db();

-- Owners read the opt-out flag with their post (the post sheet's select).
select pg_temp.act_as('c0000000-0000-4000-8000-000000000001');
select results_eq(
  $$ select listen_excluded, is_play_along from public.videos where id = 'd0000000-0000-4000-8000-000000000004' $$,
  $$ values (true, false) $$,
  'the post sheet can read listen_excluded and is_play_along');
select pg_temp.as_admin_db();

select * from finish();
rollback;
