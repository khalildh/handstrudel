-- AI songs, Suno live (20261207000000_ai_songs_suno_live.sql): the shipped settings, the owner's
-- Suno sign-in row and its refresh lease, embed results and their job JSON, the unpublish queue
-- and the scheduler's wake-up for it, and that client roles reach none of it.
begin;
select plan(101);

-- ------------------------------------------------------------ fixtures
insert into auth.users (id, email)
select ('a1600000-0000-0000-0000-0000000000' || lpad(i::text, 2, '0'))::uuid, 'ai-suno-' || i || '@test.dev'
from generate_series(1, 4) i;
update public.profiles set username = 'aisuno_' || right(id::text, 2), accepted_terms_at = now()
where id::text like 'a1600000-%';

create function pg_temp.u(n integer) returns uuid language sql immutable as $$
  select ('a1600000-0000-0000-0000-0000000000' || lpad(n::text, 2, '0'))::uuid
$$;
create function pg_temp.keys(j jsonb) returns text language sql as $$
  select string_agg(k, ',' order by k) from jsonb_object_keys(j) k
$$;
create function pg_temp.open_settings() returns void language sql as $$
  update public.ai_song_settings set
    enabled = true, provider = 'suno', tester_ids = '{}', paused_reason = null, paused_at = null,
    monthly_allowance = 1000, daily_global_cap = 100000, hourly_attempts = 1000, library_enabled = true
$$;
create function pg_temp.consent(n integer) returns void language sql as $$
  insert into public.ai_song_consents (user_id, action, version, text_sha256, platform)
  select pg_temp.u(n), 'accepted', s.consent_version, ai_song_internal.consent_hash(s.consent_text), 'ios'
    from public.ai_song_settings s
$$;
create function pg_temp.claim(job uuid) returns timestamptz language sql as $$
  select (c->>'claim')::timestamptz from public.ai_song_claim(job) c
$$;
-- Reserved, uploaded, through the gate and accepted by the provider.
create function pg_temp.generating(n integer) returns uuid language plpgsql as $$
declare
  job uuid;
  c timestamptz;
begin
  job := (public.ai_song_reserve(pg_temp.u(n), gen_random_uuid(), 'ios', 44, 1, 'US', 'lofi', null, true,
          'draft', null, 'wav', 7497644, 42.5)->'job'->>'id')::uuid;
  perform public.ai_song_mark_uploaded(pg_temp.u(n), job, true, 42.5);
  c := pg_temp.claim(job);
  perform public.ai_song_begin_submission(job, c);
  perform public.ai_song_record_submission(job, c, 'c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b,' || job::text, 0);
  return job;
end
$$;
create function pg_temp.embed(job uuid, c timestamptz, clip text, title text default 'HandStrudel AI song')
returns boolean language sql as $$
  select public.ai_song_record_embed_result(job, c, public.ai_song_reserve_result(job, c, clip, 'embed'), 55.16, title,
    'dreamy synth-pop, warm pads', 'https://suno.com/song/' || clip, 'https://cdn2.suno.ai/image_' || clip || '.jpeg')
$$;
create function pg_temp.http_queue() returns bigint language plpgsql as $$
declare n bigint;
begin
  execute 'select count(*) from net.http_request_queue' into n;
  return n;
exception when others then
  return null;
end
$$;
create temporary table http_baseline on commit drop as select pg_temp.http_queue() as n;
create function pg_temp.http_calls() returns bigint language sql as $$
  select pg_temp.http_queue() - (select n from http_baseline)
$$;

-- ============================================================ 1. shipped settings
select is((select row(enabled, provider)::text from public.ai_song_settings), '(f,none)',
          'still ships switched off with no provider');
select is((select daily_global_cap from public.ai_song_settings), 45,
          'the global day cap is 45 (100 Suno publishes a day, two per AI song, with a margin)');
select is((select column_default from information_schema.columns
            where table_schema = 'public' and table_name = 'ai_song_settings' and column_name = 'daily_global_cap'),
          '45', 'and 45 is the column default');
select is((select row(suno_songs_playlist_id, suno_uploads_playlist_id)::text from public.ai_song_settings),
          '(be429198-eaf6-41ae-8859-6bf1e9a29986,43040c9b-cbb1-4e83-acc1-f44bc812f518)',
          'the two playlists are settings with the owner''s playlists as defaults');
select is((select suno_upload_hosts from public.ai_song_settings),
          '{suno-external-api-raw-prod.s3.us-east-2.amazonaws.com}'::text[],
          'the upload host allow-list is a setting, exactly the host Suno answered with');
select throws_ok($$ update public.ai_song_settings set suno_upload_hosts = '{https://evil.example/x}' $$, '23514', null,
                 'an upload host is a bare host name');
select throws_ok($$ update public.ai_song_settings set suno_songs_playlist_id = 'a b' $$, '23514', null,
                 'a playlist id is an id');
select is(public.ai_song_suno_config(),
          '{"songs_playlist_id": "be429198-eaf6-41ae-8859-6bf1e9a29986",
            "uploads_playlist_id": "43040c9b-cbb1-4e83-acc1-f44bc812f518",
            "upload_hosts": ["suno-external-api-raw-prod.s3.us-east-2.amazonaws.com"]}'::jsonb,
          'the adapter reads exactly these settings');

-- ============================================================ 2. client roles reach none of it
select ok(not has_table_privilege('anon', 'public.ai_song_suno_credential', 'select'), 'anon cannot read the sign-in');
select ok(not has_table_privilege('authenticated', 'public.ai_song_suno_credential', 'select'),
          'a signed-in player cannot read the sign-in');
select ok(not has_table_privilege('authenticated', 'public.ai_song_unpublish', 'select'),
          'nor the unpublish queue');
select ok((select relrowsecurity from pg_class where oid = 'public.ai_song_suno_credential'::regclass),
          'row level security is on for the sign-in');
select is((select count(*) from pg_policies where tablename in ('ai_song_suno_credential', 'ai_song_unpublish')),
          0::bigint, 'and there are no policies');
select ok(has_table_privilege('service_role', 'public.ai_song_suno_credential', 'select'), 'the service role reads it');
select is((select count(*) from unnest(array[
            'public.ai_song_reserve_result(uuid, timestamptz, text, text)',
            'public.ai_song_record_embed_result(uuid, timestamptz, integer, real, text, text, text, text)',
            'public.ai_song_unpublish_claim(uuid, integer)', 'public.ai_song_unpublish_done(text, text, boolean, text)',
            'public.ai_song_suno_store_credential(text, text, text, integer, text)', 'public.ai_song_suno_status()',
            'public.ai_song_suno_begin_refresh(integer)',
            'public.ai_song_suno_finish_refresh(uuid, text, integer, text, text, text)',
            'public.ai_song_suno_refresh_failed(uuid, text, boolean, text)', 'public.ai_song_suno_invalidate_access()',
            'public.ai_song_suno_config()']) f
            where has_function_privilege('anon', f, 'execute') or has_function_privilege('authenticated', f, 'execute')
               or not has_function_privilege('service_role', f, 'execute')),
          0::bigint, 'every new function is for the service role only');

-- ============================================================ 3. the sign-in and its refresh lease
select is(public.ai_song_suno_status(), '{"connected": false, "status": "missing"}'::jsonb, 'no sign-in is stored');
select is(public.ai_song_suno_begin_refresh()->>'state', 'missing', 'so nothing can be refreshed');
select throws_ok($$ select public.ai_song_suno_store_credential('client-1', '', 'at', 900, 'api:v0') $$, 'P0001',
                 'BAD_REQUEST', 'a sign-in needs a refresh token');
select is(pg_temp.keys(public.ai_song_suno_store_credential('client-1', 'rt-first-secret', 'at-first-secret', 900,
                                                            'api:v0 offline_access visuals')),
          'access_expires_at,connected,granted_scope,has_refresh_token,last_error,last_error_at,refreshed_at,status,updated_at',
          'storing the sign-in answers its status');
select ok(public.ai_song_suno_status()::text !~ 'secret', 'the status never carries a token');
select is(public.ai_song_suno_status()->>'status', 'ok', 'the sign-in is usable');
select is(public.ai_song_suno_begin_refresh()->>'state', 'fresh', 'a fresh access token needs no refresh');

update public.ai_song_suno_credential set access_expires_at = now() + interval '30 seconds';
select is(public.ai_song_suno_begin_refresh()->>'state', 'refresh', 'an access token about to expire is refreshed');
create temporary table lease on commit drop as
  select refresh_lease as id from public.ai_song_suno_credential;
select is(public.ai_song_suno_begin_refresh()->>'state', 'busy', 'one refresh at a time: a second caller waits');
select is(public.ai_song_suno_finish_refresh(gen_random_uuid(), 'at-wrong', 900, 'rt-wrong'), false,
          'an answer without the lease is not kept');
select is((select refresh_token from public.ai_song_suno_credential), 'rt-first-secret', 'and changes nothing');
select is(public.ai_song_suno_finish_refresh((select id from lease), 'at-second', 900, 'rt-rotated', null), true,
          'the lease holder''s answer is kept');
select is((select row(access_token, refresh_token, granted_scope, refresh_lease is null, status)::text
             from public.ai_song_suno_credential),
          '(at-second,rt-rotated,"api:v0 offline_access visuals",t,ok)',
          'with the rotated refresh token saved together with the new access token, and the lease released');
select ok((select access_expires_at between now() + interval '899 seconds' and now() + interval '901 seconds'
             from public.ai_song_suno_credential), 'the access token expires when the server said');

select public.ai_song_suno_invalidate_access();
select ok((select access_expires_at <= now() from public.ai_song_suno_credential),
          'a refused access token is marked expired');
select is(public.ai_song_suno_begin_refresh()->>'state', 'refresh', 'so the next caller refreshes');
truncate lease;
insert into lease select refresh_lease from public.ai_song_suno_credential;
select is(public.ai_song_suno_finish_refresh((select id from lease), 'at-third', 900), true,
          'a refresh without a new refresh token');
select is((select refresh_token from public.ai_song_suno_credential), 'rt-rotated', 'keeps the one it has');

-- The lease lapsed while Suno answered, and another caller holds one now.
update public.ai_song_suno_credential
   set access_expires_at = now() - interval '1 second', refresh_lease = gen_random_uuid(),
       refresh_lease_until = now() + interval '60 seconds';
select is(public.ai_song_suno_finish_refresh(gen_random_uuid(), 'at-late', 900, 'rt-late', null, 'rt-rotated'), true,
          'a rotation answered after the lease lapsed is still kept while the spent refresh token is the stored one');
select is((select row(access_token, refresh_token, refresh_lease is not null, status)::text
             from public.ai_song_suno_credential), '(at-late,rt-late,t,ok)',
          'so the spent token is never all that is left, and the other caller''s lease is left alone');
select is(public.ai_song_suno_finish_refresh(gen_random_uuid(), 'at-stale', 900, 'rt-stale', null, 'rt-rotated'), false,
          'an answer for a refresh token already replaced is not kept');
select is((select refresh_token from public.ai_song_suno_credential), 'rt-late', 'and overwrites nothing');
update public.ai_song_suno_credential set refresh_lease = null, refresh_lease_until = null;

update public.ai_song_suno_credential set access_expires_at = now() - interval '1 second';
select is(public.ai_song_suno_begin_refresh()->>'state', 'refresh', 'expired again');
truncate lease;
insert into lease select refresh_lease from public.ai_song_suno_credential;
select is(public.ai_song_suno_refresh_failed((select id from lease), 'token_http_503', false), true,
          'a refresh that failed for now');
select is((select row(status, last_error, refresh_lease is null)::text from public.ai_song_suno_credential),
          '(ok,token_http_503,t)', 'leaves the sign-in usable, notes the error and frees the lease');

select pg_temp.open_settings();
update public.ai_song_settings set enabled = false, tester_ids = array[pg_temp.u(1)];
select pg_temp.consent(1);
select set_config('request.jwt.claims', json_build_object('sub', pg_temp.u(1), 'role', 'authenticated')::text, true);
select is(public.ai_song_status('ios', 44, 1, 'US')->>'available', 'true', 'a tester can use Suno while the sign-in works');

select is(public.ai_song_suno_begin_refresh()->>'state', 'refresh', 'another refresh');
truncate lease;
insert into lease select refresh_lease from public.ai_song_suno_credential;
select is(public.ai_song_suno_refresh_failed((select id from lease), 'invalid_grant', true, 'rt-replaced-meanwhile'), true,
          'invalid_grant for a refresh token that was replaced meanwhile');
select is(public.ai_song_suno_status()->>'status', 'ok', 'does not break the newer one');
update public.ai_song_suno_credential set access_expires_at = now() - interval '1 second';
select is(public.ai_song_suno_begin_refresh()->>'state', 'refresh', 'one more refresh');
truncate lease;
insert into lease select refresh_lease from public.ai_song_suno_credential;
select is(public.ai_song_suno_refresh_failed((select id from lease), 'invalid_grant', true), true,
          'Suno refused the refresh token');
select is(public.ai_song_suno_status()->>'status', 'broken', 'the owner sees that the sign-in must be done again');
select is(public.ai_song_suno_status()->>'last_error', 'invalid_grant', 'and why');
select is(public.ai_song_suno_begin_refresh()->>'state', 'broken', 'no refresh is tried with a refused token');
select is(public.ai_song_status('ios', 44, 1, 'US')->>'available', 'false',
          'a broken sign-in closes Suno AI songs, even for testers');
update public.ai_song_settings set suno_auth = 'api_key';
select is(public.ai_song_status('ios', 44, 1, 'US')->>'available', 'true',
          'unless the adapter signs in with SUNO_API_KEY (suno_auth = api_key): a stale sign-in closes nothing then');
update public.ai_song_settings set suno_auth = 'oauth';
select throws_ok($$ update public.ai_song_settings set suno_auth = 'password' $$, '23514', null,
                 'suno_auth is oauth or api_key');
update public.ai_song_settings set provider = 'fake';
select is(public.ai_song_status('ios', 44, 1, 'US')->>'available', 'true', 'but not the fake provider');
update public.ai_song_settings set provider = 'suno';
select set_config('request.jwt.claims', '', true);

select is(public.ai_song_suno_store_credential('client-2', 'rt-new', null, null, null)->>'status', 'ok',
          'signing in again repairs it');
select is((select row(client_id, refresh_token, access_token is null, last_error is null)::text
             from public.ai_song_suno_credential), '(client-2,rt-new,t,t)', 'with only the new sign-in kept');
select is(public.ai_song_suno_begin_refresh()->>'state', 'refresh', 'and its first use refreshes');
select is((select count(*) from public.ai_song_suno_credential), 1::bigint, 'there is only ever one sign-in row');

-- ============================================================ 4. embed results
select pg_temp.open_settings();
select pg_temp.consent(2);
create temporary table jobs (name text primary key, id uuid) on commit drop;
insert into jobs values ('song', pg_temp.generating(2));
create function pg_temp.song() returns uuid language sql as $$ select id from jobs where name = 'song' $$;
create temporary table claims on commit drop as select pg_temp.claim(pg_temp.song()) as c;
select is(pg_temp.embed(pg_temp.song(), (select c from claims), 'c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b'), true,
          'a published Suno clip is recorded as an embed version');
select is(public.ai_song_record_embed_result(pg_temp.song(), (select c from claims),
            public.ai_song_reserve_result(pg_temp.song(), (select c from claims), '8e75a127-da75-401d-b7a7-c90bc567ad2a'),
            137.12, '  ', null, 'https://evil.example/song/x', 'https://evil.example/i.jpeg'), true,
          'a second one, with links that are not Suno''s');
select is((select row(playback, content_type, bytes, title, song_url, cover_image_url)::text
             from public.ai_song_results where provider_result_id = '8e75a127-da75-401d-b7a7-c90bc567ad2a'),
          '(embed,,,,,)', 'other hosts'' links and a blank title are not stored');
select throws_ok($$ update public.ai_song_results set content_type = 'audio/mpeg', bytes = 10 where playback = 'embed' $$,
                 '23514', null, 'an embed version has no file');
select is(public.ai_song_finish(pg_temp.song(), (select c from claims), 'ready'), true, 'embed versions make a job ready');
select is(public.ai_song_get(pg_temp.u(2), pg_temp.song())->'job'->'versions'->0,
          '{"n": 1, "content_type": null, "ext": null, "bytes": null, "seconds": 55.16, "reported": false, "url": null,
            "url_expires_at": null, "playback": {"kind": "embed", "embed_url": "https://suno.com/embed/c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b"},
            "clip_id": "c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b", "title": "HandStrudel AI song",
            "style": "dreamy synth-pop, warm pads", "song_url": "https://suno.com/song/c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b",
            "cover_image_url": "https://cdn2.suno.ai/image_c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b.jpeg"}'::jsonb,
          'an embed version carries the Suno player link and the clip''s metadata, and no file');
select is(jsonb_array_length(public.ai_song_list(pg_temp.u(2), 20, null, null)->'jobs'->0->'versions'), 2,
          'both versions are listed');

-- ============================================================ 5. unpublish on report and delete
select is((select count(*) from public.ai_song_unpublish), 0::bigint, 'nothing to unpublish yet');
select public.ai_song_report(pg_temp.u(2), pg_temp.song(), 1, 'other', null);
select is((select count(*) from public.ai_song_unpublish), 0::bigint, 'a report of kind "other" hides nothing');
select public.ai_song_report(pg_temp.u(2), pg_temp.song(), 1, 'offensive', null);
select is((select row(provider, clip_id, reason, job_id = pg_temp.song())::text from public.ai_song_unpublish),
          '(suno,c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b,reported,t)', 'a report queues that version''s unpublish');
select is(public.ai_song_get(pg_temp.u(2), pg_temp.song())->'job'->'versions'->0->'playback'->>'embed_url', null,
          'and the reported version has no player link');
select is(public.ai_song_get(pg_temp.u(2), pg_temp.song())->'job'->'versions'->0->>'song_url', null, 'nor a song link');
select is(public.ai_song_get(pg_temp.u(2), pg_temp.song())->'job'->'versions'->0->>'clip_id', null,
          'nor the clip id the player link could be rebuilt from');
select is(public.ai_song_get(pg_temp.u(2), pg_temp.song())->'job'->'versions'->1->>'clip_id',
          '8e75a127-da75-401d-b7a7-c90bc567ad2a', 'the other version keeps its clip id');

select is(jsonb_array_length(public.ai_song_unpublish_claim(gen_random_uuid())), 0, 'another job''s work is not handed out');
select is(public.ai_song_unpublish_claim(pg_temp.song()),
          '[{"provider": "suno", "clip_id": "c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b", "reason": "reported"}]'::jsonb,
          'the job''s unpublish work is handed out');
select is(jsonb_array_length(public.ai_song_unpublish_claim()), 0, 'and leased, so not twice');
select public.ai_song_unpublish_done('suno', 'c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b', false, 'http_unavailable');
select is((select row(attempts, done_at is null, claimed_at is null, last_error,
                      next_attempt_at > now() + interval '50 seconds')::text from public.ai_song_unpublish),
          '(1,t,t,http_unavailable,t)', 'a failure is retried later');

select public.ai_song_delete(pg_temp.u(2), pg_temp.song());
select is((select string_agg(clip_id || ':' || reason || ':' || attempts, ',' order by clip_id) from public.ai_song_unpublish),
          '8e75a127-da75-401d-b7a7-c90bc567ad2a:deleted:0,c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b:deleted:0',
          'deleting the song queues every version''s unpublish, at once');
select is(jsonb_array_length(public.ai_song_unpublish_claim(null, 10)), 2, 'both are handed out');
select public.ai_song_unpublish_done('suno', 'c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b', true);
select is((select row(done_at is not null, last_error)::text from public.ai_song_unpublish
            where clip_id = 'c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b'), '(t,)', 'a success is done');
update public.ai_song_unpublish set attempts = 39, claimed_at = null where done_at is null;
select public.ai_song_unpublish_done('suno', '8e75a127-da75-401d-b7a7-c90bc567ad2a', false, 'forbidden');
select is((select row(done_at is not null, attempts, last_error)::text from public.ai_song_unpublish
            where clip_id = '8e75a127-da75-401d-b7a7-c90bc567ad2a'), '(t,40,forbidden)',
          'after 40 tries it is given up, with its error kept for the owner');

-- ============================================================ 5b. clips that were never recorded
select pg_temp.consent(3);
select pg_temp.consent(4);
create function pg_temp.queued(job uuid) returns text language sql as $$
  select coalesce(string_agg(clip_id || ':' || reason, ',' order by clip_id), '')
    from public.ai_song_unpublish where job_id = job and done_at is null
$$;
create function pg_temp.job(name text) returns uuid language sql as $$ select id from jobs where jobs.name = $1 $$;
-- Suno answered publish_pending (it publishes the clip by itself when it finishes): the worker
-- reserved the clip as an embed and let the job wait; then the job timed out and was deleted.
insert into jobs values ('pending', pg_temp.generating(3));
truncate claims;
insert into claims select pg_temp.claim(pg_temp.job('pending'));
select is(public.ai_song_reserve_result(pg_temp.job('pending'), (select c from claims),
            '0aaaaaaa-0000-4000-8000-000000000001', 'embed'), 1, 'a clip about to be published is reserved as an embed');
select is(public.ai_song_release(pg_temp.job('pending'), (select c from claims), 15, 'wait'), true,
          'publish_pending: the job waits');
select is(pg_temp.queued(pg_temp.job('pending')), '', 'nothing to unpublish while it may still be recorded');
update public.ai_song_jobs set uploaded_at = now() - interval '3 hours' where id = pg_temp.job('pending');
select ai_song_internal.expire_stale(null);
select is((select row(status, failure)::text from public.ai_song_jobs where id = pg_temp.job('pending')),
          '(failed,timeout)', 'the job times out without a version');
select is(pg_temp.queued(pg_temp.job('pending')), '0aaaaaaa-0000-4000-8000-000000000001:failed',
          'so the clip Suno may still publish is queued to be unpublished');
select public.ai_song_delete(pg_temp.u(3), pg_temp.job('pending'));
select is(pg_temp.queued(pg_temp.job('pending')), '0aaaaaaa-0000-4000-8000-000000000001:deleted',
          'publish_pending, then delete: the clip is in ai_song_unpublish');

-- A ready job that ended without one of its clips (published, then the record failed until the
-- worker gave up): that clip only.
insert into jobs values ('partial', pg_temp.generating(4));
truncate claims;
insert into claims select pg_temp.claim(pg_temp.job('partial'));
select is(pg_temp.embed(pg_temp.job('partial'), (select c from claims), '0bbbbbbb-0000-4000-8000-000000000001'), true,
          'one version recorded');
select is(public.ai_song_reserve_result(pg_temp.job('partial'), (select c from claims),
            '0bbbbbbb-0000-4000-8000-000000000002', 'embed'), 2, 'the second clip reserved and published, never recorded');
select is(public.ai_song_finish(pg_temp.job('partial'), (select c from claims), 'ready'), true,
          'the worker gives up on it: ready with one version');
select is(pg_temp.queued(pg_temp.job('partial')), '0bbbbbbb-0000-4000-8000-000000000002:discarded',
          'the clip it ended without is queued, the one it shows is not');
select is(public.ai_song_record_embed_result(pg_temp.job('partial'), (select c from claims), 2, 60, 't', 's', null, null),
          false, 'a record that comes too late is refused');
select is(pg_temp.queued(pg_temp.job('partial')), '0bbbbbbb-0000-4000-8000-000000000002:discarded',
          'and its clip stays queued (by SQL, not a one-off call)');

-- A job that fails after publishing: every clip.
insert into jobs values ('failing', pg_temp.generating(3));
truncate claims;
insert into claims select pg_temp.claim(pg_temp.job('failing'));
select is(pg_temp.embed(pg_temp.job('failing'), (select c from claims), '0ccccccc-0000-4000-8000-000000000001'), true,
          'a version recorded');
select is(public.ai_song_finish(pg_temp.job('failing'), (select c from claims), 'failed', 'provider_error'), true,
          'and then the job fails');
select is(pg_temp.queued(pg_temp.job('failing')), '0ccccccc-0000-4000-8000-000000000001:failed',
          'a failed job shows nothing, so all its clips are queued');

-- Audio versions are files of ours: never queued.
insert into jobs values ('audio', pg_temp.generating(4));
truncate claims;
insert into claims select pg_temp.claim(pg_temp.job('audio'));
select is(public.ai_song_reserve_result(pg_temp.job('audio'), (select c from claims), 'a'), 1,
          'an audio result is reserved as audio');
select is(public.ai_song_finish(pg_temp.job('audio'), (select c from claims), 'failed', 'provider_error'), true,
          'its job fails');
select is(pg_temp.queued(pg_temp.job('audio')), '', 'and nothing is queued for it');
select throws_ok($$ select public.ai_song_reserve_result(gen_random_uuid(), now(), 'a b', 'embed') $$, 'P0001', 'BAD_REQUEST',
                 'an embed result id is a clip id');
update public.ai_song_unpublish set done_at = now() where done_at is null;

-- ============================================================ 6. the scheduler wakes the worker for it
select public.ai_song_sweep(500);
update public.ai_song_jobs set objects_deleted_at = now(), source_deleted_at = now();
select lives_ok($$ select ai_song_internal.kick_worker() $$, 'with nothing due');
select is(pg_temp.http_calls(), 0::bigint, 'the scheduler makes no call');
update public.ai_song_unpublish set done_at = null, next_attempt_at = now() - interval '1 second', claimed_at = null
 where clip_id = '8e75a127-da75-401d-b7a7-c90bc567ad2a';
select throws_ok($$ select ai_song_internal.kick_worker() $$, 'P0001', null,
                 'due unpublish work wakes the worker (here: fails visibly without its Vault secrets)');

select * from finish();
rollback;
