-- AI songs: one free creation per account, then HandStrudel+ (docs/ai-songs.md 2.7, 4.2, 5.6, 8.3,
-- 15.12; migration 20261207000200_ai_songs_free_trial.sql). Simultaneous requests for the single
-- free creation are also run for real by supabase/tests/concurrency/ai_song_reserve.sh (scenario E).
begin;
select plan(86);

-- ------------------------------------------------------------ fixtures
insert into auth.users (id, email)
select ('a15f7000-0000-0000-0000-0000000000' || lpad(i::text, 2, '0'))::uuid, 'ai-song-free-' || i || '@test.dev'
from generate_series(1, 12) i;
update public.profiles set username = 'aisongfree_' || right(id::text, 2), accepted_terms_at = now()
where id::text like 'a15f7000-%';

create function pg_temp.u(n integer) returns uuid language sql immutable as $$
  select ('a15f7000-0000-0000-0000-0000000000' || lpad(n::text, 2, '0'))::uuid
$$;
create function pg_temp.sign_in(n integer) returns text language sql as $$
  select set_config('request.jwt.claims',
    case when n is null then '' else json_build_object('sub', pg_temp.u(n), 'role', 'authenticated')::text end, true)
$$;
create function pg_temp.keys(j jsonb) returns text language sql as $$
  select string_agg(k, ',' order by k) from jsonb_object_keys(j) k
$$;
create function pg_temp.status(n integer) returns jsonb language plpgsql as $$
begin
  perform pg_temp.sign_in(n);
  return public.ai_song_status('ios', 44, 1, 'US');
end
$$;
create function pg_temp.free(n integer) returns integer language sql as $$
  select (pg_temp.status(n)->>'free_remaining')::integer
$$;
create function pg_temp.open_settings() returns void language sql as $$
  update public.ai_song_settings set
    enabled = true, provider = 'suno', tester_ids = '{}', paused_reason = null, paused_at = null,
    breaker_failures = 0, ios_enabled = true, android_enabled = true, min_ios_build = 0, min_android_build = 0,
    min_contract = 1, blocked_regions = '{}', requires_plus = true, free_creations = 1, monthly_allowance = 5,
    failure_slack = 2, daily_global_cap = 100000, hourly_attempts = 1000, allow_vocals = false,
    library_enabled = true, source_format = 'wav', min_source_seconds = 6, max_source_seconds = 60,
    generation_timeout_minutes = 20
$$;
insert into public.ai_song_consents (user_id, action, version, text_sha256, platform)
select p.id, 'accepted', s.consent_version, ai_song_internal.consent_hash(s.consent_text), 'ios'
  from public.profiles p, public.ai_song_settings s where p.id::text like 'a15f7000-%';

create function pg_temp.reserve(n integer, plus boolean default false, dry boolean default false) returns jsonb
language sql as $$
  select public.ai_song_reserve(pg_temp.u(n), gen_random_uuid(), 'ios', 44, 1, 'US', 'lofi', null, true,
    'draft', null, 'wav', 7497644, 42.5, dry, plus)
$$;
-- The code a reservation is refused with, or 'ok'. A refusal rolls back whatever the call did.
create function pg_temp.refusal(n integer, plus boolean default false, dry boolean default false)
returns text language plpgsql as $$
begin
  perform pg_temp.reserve(n, plus, dry);
  return 'ok';
exception when others then
  return sqlerrm;
end
$$;
create function pg_temp.job_of(r jsonb) returns uuid language sql as $$ select (r->'job'->>'id')::uuid $$;
create function pg_temp.upload(n integer, job uuid) returns jsonb language sql as $$
  select public.ai_song_mark_uploaded(pg_temp.u(n), job, true, 42.5)
$$;
create function pg_temp.claim(job uuid) returns timestamptz language sql as $$
  select (c->>'claim')::timestamptz from public.ai_song_claim(job) c
$$;
-- Queued, through the gate and accepted by the provider.
create function pg_temp.generating(n integer, plus boolean default false) returns uuid language plpgsql as $$
declare
  job uuid := pg_temp.job_of(pg_temp.reserve(n, plus));
  c timestamptz;
begin
  perform pg_temp.upload(n, job);
  c := pg_temp.claim(job);
  perform public.ai_song_begin_submission(job, c);
  perform public.ai_song_record_submission(job, c, 'p-' || job::text, 0);
  return job;
end
$$;
create function pg_temp.ready(n integer, plus boolean default false) returns uuid language plpgsql as $$
declare
  job uuid := pg_temp.generating(n, plus);
  c timestamptz := pg_temp.claim(job);
begin
  perform public.ai_song_record_result(job, c, public.ai_song_reserve_result(job, c, 'a'), 'audio/mpeg', 3145728, 131.2);
  perform public.ai_song_finish(job, c, 'ready');
  return job;
end
$$;
-- Sent to the provider (through the gate), then failed. With nothing_started the provider's answer
-- said nothing was made, which only counts before it accepted the job (ai_song_finish), so that
-- job stops at the gate; the other is accepted first.
create function pg_temp.failed_after_sending(n integer, nothing_started boolean default false) returns uuid
language plpgsql as $$
declare
  job uuid;
  c timestamptz;
begin
  if nothing_started then
    job := pg_temp.job_of(pg_temp.reserve(n));
    perform pg_temp.upload(n, job);
    c := pg_temp.claim(job);
    perform public.ai_song_begin_submission(job, c);
  else
    job := pg_temp.generating(n);
    c := pg_temp.claim(job);
  end if;
  perform public.ai_song_finish(job, c, 'failed', 'provider_error', nothing_started);
  return job;
end
$$;
-- A row in a given state, for the counting rules.
create function pg_temp.seed(n integer, st text, fail text default null, uploaded timestamptz default now(),
    sent timestamptz default null)
returns uuid language sql as $$
  insert into public.ai_song_jobs (user_id, request_id, status, failure, provider, platform, consent_version,
    style_preset, style_label, style_prompt, instrumental, source_format, source_bytes, source_seconds,
    created_at, upload_url_expires_at, uploaded_at, submit_started_at, finished_at, next_check_at)
  values (pg_temp.u(n), gen_random_uuid(), st, fail, 'suno', 'ios', 1, 'lofi', 'Lo-fi', 'lo-fi', true,
    'wav', 7497644, 42.5, coalesce(uploaded, now()) - interval '1 minute', now() + interval '11 minutes', uploaded, sent,
    case when st in ('ready', 'failed') then now() end, case when st in ('queued', 'generating') then now() end)
  returning id
$$;

-- ============================================================ 1. the shipped settings
select is((select row(requires_plus, free_creations, monthly_allowance)::text from public.ai_song_settings),
          '(f,1,5)', 'ships with HandStrudel+ not required, one free creation and five AI songs a month');
select is((select column_default from information_schema.columns
            where table_schema = 'public' and table_name = 'ai_song_settings' and column_name = 'monthly_allowance'),
          '5', 'a new install defaults to five AI songs a month');
select is((select column_default from information_schema.columns
            where table_schema = 'public' and table_name = 'ai_song_settings' and column_name = 'free_creations'),
          '1', 'and to one free creation');
select throws_ok($$ update public.ai_song_settings set free_creations = -1 $$, '23514', null,
                 'free_creations cannot be negative');
select is((select column_default from information_schema.columns
            where table_schema = 'public' and table_name = 'ai_song_jobs' and column_name = 'free_trial'),
          'false', 'jobs are not free-trial jobs unless the reservation says so');

-- Client roles: nothing new is reachable.
set local role authenticated;
select pg_temp.sign_in(1);
select throws_ok($$ select public.ai_song_reserve(auth.uid(), gen_random_uuid(), 'ios', 44, 1, 'US', 'lofi', null, true,
                      'draft', null, 'wav', 7497644, 42.5, false, true) $$, '42501', null,
                 'members cannot call ai_song_reserve, with or without p_plus');
select throws_ok($$ select ai_song_internal.plus_seen(auth.uid()) $$, '42501', null,
                 'nor the helpers');
reset role;
set local role anon;
select throws_ok($$ select public.ai_song_reserve(gen_random_uuid(), gen_random_uuid(), 'ios', 44, 1, 'US', 'lofi', null,
                      true, 'draft', null, 'wav', 7497644, 42.5) $$, '42501', null, 'nor can anyone signed out');
reset role;

-- ============================================================ 2. HandStrudel+ not required: as before
select pg_temp.open_settings();
update public.ai_song_settings set requires_plus = false;
select is(pg_temp.free(1), 0, 'without the requirement nothing is "free": free_remaining is 0');
select is(pg_temp.status(1)->'plus_active', 'false'::jsonb, 'and plus_active is false with no lookup');
select is(pg_temp.reserve(1, dry => true)->'free_remaining', '0'::jsonb, 'the dry run answers 0 as well');
select is(pg_temp.refusal(1), 'ok', 'a reservation needs no HandStrudel+');
select is((select free_trial from public.ai_song_jobs where user_id = pg_temp.u(1)), false,
          'and is not a free-trial job');
select pg_temp.ready(1);
select is(pg_temp.refusal(1), 'ok', 'a second AI song needs no HandStrudel+ either');
delete from public.ai_song_jobs;

-- ============================================================ 3. the free creation is used once
select pg_temp.open_settings();
select is(pg_temp.keys(pg_temp.status(2)),
          'active_job,allowance,available,consent,contract,copy,daily_capacity,daily_resets_at,free_remaining,library,plus_active,poll_seconds,requires_plus,save,share,signed_in,source,style,vocals',
          'signed in: the nineteen keys, free_remaining and plus_active included');
select is(pg_temp.status(2) - '{consent,allowance,daily_resets_at,source,style,copy,active_job,daily_capacity,vocals,save,share,poll_seconds}'::text[],
          '{"contract": 1, "available": true, "signed_in": true, "library": false, "requires_plus": true,
            "free_remaining": 1, "plus_active": false}'::jsonb,
          'a new account has its one free creation');
select is((pg_temp.status(2)->'allowance') - 'resets_at', '{"limit": 5, "used": 0, "remaining": 5}'::jsonb,
          'the allowance shows HandStrudel+''s month');
select is(pg_temp.reserve(2, dry => true) - 'provider',
          '{"replayed": false, "dry_run": true, "requires_plus": true, "plus_counts_promotional": false,
            "free_remaining": 1}'::jsonb,
          'the dry run tells the handler a free creation is left, so it need not ask RevenueCat');
create temporary table j (name text primary key, id uuid) on commit drop;
insert into j values ('free', pg_temp.job_of(pg_temp.reserve(2)));
select is((select free_trial from public.ai_song_jobs where id = (select id from j where name = 'free')), true,
          'without HandStrudel+ the reservation takes the free path');
select is(pg_temp.free(2), 1, 'a reservation alone uses nothing');
select is(pg_temp.upload(2, (select id from j where name = 'free'))->>'refusal', null, 'the upload queues it');
select is(pg_temp.free(2), 0, 'once queued it uses the free creation');
select is(pg_temp.refusal(2), 'ANOTHER_IN_PROGRESS', 'while it is in the making the next one waits as before');
update public.ai_song_jobs set status = 'ready', finished_at = now(), next_check_at = null
 where id = (select id from j where name = 'free');
select is(pg_temp.free(2), 0, 'a ready AI song keeps it used');
select is(pg_temp.reserve(2, dry => true)->'free_remaining', '0'::jsonb,
          'the dry run passes (HandStrudel+ is checked after it) and says none is left');
select is(pg_temp.refusal(2), 'PLUS_REQUIRED', 'without HandStrudel+ the second AI song is refused');
select is(pg_temp.refusal(2, plus => true), 'ok', 'with HandStrudel+ confirmed it is allowed');
select is((select free_trial from public.ai_song_jobs where user_id = pg_temp.u(2) and status = 'awaiting_upload'), false,
          'and is not a free-trial job');
update public.ai_song_jobs set deleted_at = now() where id = (select id from j where name = 'free');
select is(pg_temp.free(2), 0, 'deleting the free AI song does not give it back');
select is(pg_temp.refusal(2), 'PLUS_REQUIRED', 'so it cannot be used to make another');
update public.ai_song_jobs set uploaded_at = now() - interval '400 days', created_at = now() - interval '400 days'
 where id = (select id from j where name = 'free');
select is(pg_temp.free(2), 0, 'it counts for the account''s whole life, not for a month');
select is(pg_temp.refusal(2), 'PLUS_REQUIRED', 'a new month brings no new free creation');

-- ============================================================ 4. a creation that made nothing gives it back
select pg_temp.seed(3, 'failed', 'source_invalid', uploaded => null);
select pg_temp.seed(3, 'failed', 'daily_cap', uploaded => null);
select pg_temp.seed(3, 'failed', 'unavailable');
select pg_temp.seed(3, 'failed', 'canceled');
select pg_temp.seed(3, 'failed', 'upload_expired', uploaded => null);
select is(pg_temp.free(3), 1, 'failures before the provider was asked do not use the free creation');
select is(pg_temp.refusal(3), 'ok', 'and the account can still create without HandStrudel+');
select pg_temp.failed_after_sending(3, nothing_started => true);
select is((select count(*) from public.ai_song_jobs where user_id = pg_temp.u(3) and submit_started_at is not null),
          0::bigint, '(that job is stamped as nothing started)');
select is(pg_temp.free(3), 1, 'nor does an answer that said nothing was started');
select pg_temp.failed_after_sending(3);
select is(pg_temp.free(3), 1, 'a failure after sending gives the free creation back: min(1 - 0, 1 + 2 - 1)');
select is(pg_temp.status(3)->'plus_active', 'false'::jsonb, 'still without HandStrudel+');
select pg_temp.failed_after_sending(3);
select is(pg_temp.free(3), 1, 'and a second: min(1 - 0, 1 + 2 - 2)');
select is(pg_temp.refusal(3), 'ok', 'there is still one try');
select pg_temp.failed_after_sending(3);
select is(pg_temp.free(3), 0, 'a third try that failed uses up the tries: min(1 - 0, 1 + 2 - 3)');
select is(pg_temp.refusal(3), 'PLUS_REQUIRED', 'so failures cannot be repeated without bound');
select is(pg_temp.refusal(3, plus => true), 'ok', 'a member still has the month (3 tries of 5 + 2)');

-- A free creation that times out without a version is given back, one with a version is used.
select pg_temp.open_settings();
insert into j values ('stuck', pg_temp.generating(4));
update public.ai_song_jobs set uploaded_at = now() - interval '21 minutes' where id = (select id from j where name = 'stuck');
select is(pg_temp.free(4), 1, 'a free AI song that timed out without a version is given back');
select is((select failure from public.ai_song_jobs where id = (select id from j where name = 'stuck')), 'timeout',
          '(the status call closed it as timeout)');

-- ============================================================ 5. two reservations, one free creation
select pg_temp.open_settings();
insert into j values ('first', pg_temp.job_of(pg_temp.reserve(5)));
insert into j values ('second', pg_temp.job_of(pg_temp.reserve(5)));
select is((select status || '/' || failure from public.ai_song_jobs where id = (select id from j where name = 'first')),
          'failed/canceled', 'the second reservation closes the first, so only one can become queued');
select is(pg_temp.upload(5, (select id from j where name = 'first'))->'job'->>'status', 'failed',
          'uploading the first afterwards changes nothing');
select is(pg_temp.upload(5, (select id from j where name = 'second'))->'job'->>'status', 'queued',
          'the second is queued');
select is((select count(*) from public.ai_song_jobs where user_id = pg_temp.u(5) and status in ('queued', 'generating', 'ready')),
          1::bigint, 'exactly one AI song took the free creation');
select is(pg_temp.refusal(5), 'ANOTHER_IN_PROGRESS', 'a third reservation waits for it');
update public.ai_song_jobs set status = 'ready', finished_at = now(), next_check_at = null
 where id = (select id from j where name = 'second');
select is(pg_temp.refusal(5), 'PLUS_REQUIRED', 'and once it is made, the next needs HandStrudel+');

-- Queued first, then a second reservation: it cannot take the free creation again.
insert into j values ('queued-first', pg_temp.job_of(pg_temp.reserve(6)));
select pg_temp.upload(6, (select id from j where name = 'queued-first'));
select is(pg_temp.refusal(6), 'ANOTHER_IN_PROGRESS', 'a reservation while the free one is in the making is refused');
update public.ai_song_jobs set status = 'failed', failure = 'provider_error', finished_at = now(),
       next_check_at = null, submit_started_at = now()
 where id = (select id from j where name = 'queued-first');
select is(pg_temp.refusal(6), 'ok', 'after it failed the free creation can be tried again');

-- ============================================================ 6. members: the month, and no return when Plus ends
select pg_temp.open_settings();
select pg_temp.ready(7, plus => true);
select is(pg_temp.free(7), 0, 'an AI song made with HandStrudel+ also counts against the free creation');
select is(pg_temp.refusal(7), 'PLUS_REQUIRED', 'so after HandStrudel+ ends there is no free one left');
select pg_temp.seed(7, 'ready', sent => now());
select pg_temp.seed(7, 'ready', sent => now());
select pg_temp.seed(7, 'ready', sent => now());
select is((pg_temp.status(7)->'allowance') - 'resets_at', '{"limit": 5, "used": 4, "remaining": 1}'::jsonb,
          'a member has five a month');
select is(pg_temp.refusal(7, plus => true), 'ok', 'the fifth is allowed');
select pg_temp.seed(7, 'ready', sent => now());
select is(pg_temp.refusal(7, plus => true), 'ALLOWANCE_USED', 'the sixth this month is refused as before');
select is(pg_temp.refusal(7), 'ALLOWANCE_USED', 'the month is checked before HandStrudel+ (4.6 order)');
update public.ai_song_jobs set uploaded_at = ai_song_internal.month_start() - interval '1 second',
                               submit_started_at = ai_song_internal.month_start() - interval '1 second'
 where user_id = pg_temp.u(7);
select is(pg_temp.refusal(7, plus => true), 'ok', 'next month a member has five again');

-- The month applies to the free path too, and the cheap refusals come first.
update public.ai_song_settings set monthly_allowance = 0;
select is(pg_temp.refusal(8), 'ALLOWANCE_USED', 'an allowance of 0 stops the free creation too');
update public.ai_song_settings set monthly_allowance = 5, daily_global_cap = 0;
select is(pg_temp.refusal(7), 'DAILY_CAP', 'a full day answers DAILY_CAP before PLUS_REQUIRED');
select pg_temp.open_settings();

-- ============================================================ 7. the owner's knobs
update public.ai_song_settings set free_creations = 0;
select is(pg_temp.free(8), 0, 'free_creations = 0: HandStrudel+ only');
select is(pg_temp.refusal(8), 'PLUS_REQUIRED', 'and a new account needs HandStrudel+ for its first');
update public.ai_song_settings set free_creations = 2;
select pg_temp.ready(8);
select is(pg_temp.free(8), 1, 'free_creations = 2 leaves one after the first');
select is(pg_temp.refusal(8), 'ok', 'which can be used');
select pg_temp.open_settings();
select is(pg_temp.free(8), 0, 'lowering it again leaves nothing');

-- ============================================================ 8. signed out
select pg_temp.open_settings();
select pg_temp.sign_in(null);
select is(pg_temp.keys(public.ai_song_status('ios', 44, 1, 'US')),
          'available,contract,copy,daily_capacity,daily_resets_at,library,signed_in,source',
          'signed out: the eight keys, without free_remaining or plus_active (a missing key reads as 0 / false)');
update public.ai_song_settings set enabled = false;
select is(public.ai_song_status('ios', 44, 1, 'US'),
          '{"contract": 1, "available": false, "signed_in": false, "library": false}'::jsonb,
          'signed out and off: still the four keys');

-- ============================================================ 9. testers
select pg_temp.open_settings();
update public.ai_song_settings set enabled = false, provider = 'fake', tester_ids = array[pg_temp.u(9)];
select is(pg_temp.status(9)->'available', 'true'::jsonb, 'a tester can use AI songs while they are off');
select is(pg_temp.free(9), 1, 'and has the free creation like everyone');
select is(pg_temp.refusal(10), 'AI_SONG_UNAVAILABLE', 'a non-tester is refused as before, before anything about HandStrudel+');
select pg_temp.ready(9);
select is(pg_temp.refusal(9), 'PLUS_REQUIRED', 'testers bypass the switch, not the HandStrudel+ rule');
select is(pg_temp.refusal(9, plus => true), 'ok', 'with HandStrudel+ a tester has the month');
update public.ai_song_settings set requires_plus = false;
select is(pg_temp.refusal(9), 'ok', 'and with the requirement off, a tester creates as before');

-- ============================================================ 10. plus_active, the server's view
select pg_temp.open_settings();
select is(public.ai_song_plus_begin(pg_temp.u(11)), 'check', 'a lookup starts');
select is(pg_temp.status(11)->'plus_active', 'false'::jsonb, 'an unfinished or failed lookup is not HandStrudel+');
select public.ai_song_plus_confirm(pg_temp.u(11));
select is(pg_temp.status(11)->'plus_active', 'true'::jsonb, 'a confirmed lookup is');
select is(pg_temp.free(11), 1, 'HandStrudel+ does not take the free creation away before it is used');
update public.ai_song_plus_checks set checked_at = now() - interval '25 hours' where user_id = pg_temp.u(11);
select is(pg_temp.status(11)->'plus_active', 'false'::jsonb, 'a lookup older than a day no longer counts');
insert into public.ai_song_plus_checks (user_id, has_plus, checked_at) values (pg_temp.u(11), true, now() - interval '1 hour');
insert into public.ai_song_plus_checks (user_id, has_plus, checked_at) values (pg_temp.u(11), false, now());
select is(pg_temp.status(11)->'plus_active', 'false'::jsonb, 'the newest lookup decides');
select is(pg_temp.status(12)->'plus_active', 'false'::jsonb, 'another account''s lookup is not this one''s');
update public.ai_song_settings set requires_plus = false;
select is(pg_temp.status(11)->'free_remaining', '0'::jsonb, 'without the requirement free_remaining is 0');
select pg_temp.open_settings();

-- ============================================================ 11. replays are not re-checked
select pg_temp.ready(12);
update public.ai_song_settings set free_creations = 0;
select is(pg_temp.refusal(12), 'PLUS_REQUIRED', 'without a free creation the account is refused');
select is((select count(*) from public.ai_song_jobs where user_id = pg_temp.u(12)), 1::bigint,
          'and the refusal wrote nothing');
select is(public.ai_song_reserve(pg_temp.u(12), (select request_id from public.ai_song_jobs where user_id = pg_temp.u(12)),
            'ios', 44, 1, 'US', 'lofi', null, true, 'draft', null, 'wav', 7497644, 42.5)->>'replayed', 'true',
          'a replay of an earlier request answers its job as before');

select * from finish();
rollback;
