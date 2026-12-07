-- AI songs: the shipped (off) state, client access, availability, consent, the reservation
-- rules in their documented order, the month and day counts, the submission gate, the worker
-- functions, pushes, time-outs, the breaker, reads, deletion, account deletion and the scheduler.
-- Simultaneous requests are covered by supabase/tests/concurrency/ai_song_reserve.sh.
begin;
select plan(501);

-- ------------------------------------------------------------ fixtures
-- Accounts 1 to 19 have a finished profile; 20 does not.
insert into auth.users (id, email)
select ('a1500000-0000-0000-0000-0000000000' || lpad(i::text, 2, '0'))::uuid, 'ai-song-' || i || '@test.dev'
from generate_series(1, 20) i;
update public.profiles set username = 'aisong_' || right(id::text, 2), accepted_terms_at = now()
where id::text like 'a1500000-%' and id <> 'a1500000-0000-0000-0000-000000000020';

create function pg_temp.u(n integer) returns uuid language sql immutable as $$
  select ('a1500000-0000-0000-0000-0000000000' || lpad(n::text, 2, '0'))::uuid
$$;
create function pg_temp.rid(n integer) returns uuid language sql immutable as $$
  select ('a15f0000-0000-0000-0000-' || lpad(n::text, 12, '0'))::uuid
$$;
-- Sign in as account n for the RPCs that read auth.uid(); null signs out.
create function pg_temp.sign_in(n integer) returns text language sql as $$
  select set_config('request.jwt.claims',
    case when n is null then '' else json_build_object('sub', pg_temp.u(n), 'role', 'authenticated')::text end, true)
$$;
create function pg_temp.keys(j jsonb) returns text language sql as $$
  select string_agg(k, ',' order by k) from jsonb_object_keys(j) k
$$;
create function pg_temp.status(platform text default 'ios', build integer default 44, contract integer default 1,
                               region text default 'US') returns jsonb language sql as $$
  select public.ai_song_status(platform, build, contract, region)
$$;
-- A known, open configuration; each section changes what it tests.
create function pg_temp.open_settings() returns void language sql as $$
  update public.ai_song_settings set
    enabled = true, provider = 'suno', tester_ids = '{}', paused_reason = null, paused_at = null,
    breaker_failures = 5, ios_enabled = true, android_enabled = true, min_ios_build = 0, min_android_build = 0,
    min_contract = 1, blocked_regions = '{}', requires_plus = false, monthly_allowance = 1000, failure_slack = 2,
    daily_global_cap = 100000, hourly_attempts = 1000, allow_vocals = false, allow_save = true, allow_share = true,
    library_enabled = true, source_format = 'wav', min_source_seconds = 6, max_source_seconds = 60,
    generation_timeout_minutes = 20, poll_seconds = 5, result_retention_days = null
$$;
create function pg_temp.consent(n integer) returns void language sql as $$
  insert into public.ai_song_consents (user_id, action, version, text_sha256, platform)
  select pg_temp.u(n), 'accepted', s.consent_version, ai_song_internal.consent_hash(s.consent_text), 'ios'
    from public.ai_song_settings s
$$;
create function pg_temp.reserve(n integer, req uuid default null, preset text default 'lofi', txt text default null,
    instrumental boolean default true, kind text default 'draft', fmt text default 'wav',
    bytes integer default 7497644, seconds real default 42.5, dry boolean default false,
    platform text default 'ios', build integer default 44, contract integer default 1, region text default 'US')
returns jsonb language sql as $$
  select public.ai_song_reserve(pg_temp.u(n), coalesce(req, gen_random_uuid()), platform, build, contract, region,
    preset, txt, instrumental, kind, '5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10', fmt, bytes, seconds, dry)
$$;
-- The code a reservation is refused with, or 'ok'. A refusal rolls back whatever the call did.
create function pg_temp.refusal(n integer, req uuid default null, preset text default 'lofi', txt text default null,
    instrumental boolean default true, kind text default 'draft', fmt text default 'wav',
    bytes integer default 7497644, seconds real default 42.5, dry boolean default true,
    platform text default 'ios', build integer default 44, contract integer default 1, region text default 'US')
returns text language plpgsql as $$
begin
  perform pg_temp.reserve(n, req, preset, txt, instrumental, kind, fmt, bytes, seconds, dry, platform, build, contract, region);
  return 'ok';
exception when others then
  return sqlerrm;
end
$$;
-- Reserve and upload: a queued job.
create function pg_temp.queued(n integer) returns uuid language plpgsql as $$
declare job uuid;
begin
  job := (pg_temp.reserve(n)->'job'->>'id')::uuid;
  perform public.ai_song_mark_uploaded(pg_temp.u(n), job, true, 42.5);
  return job;
end
$$;
create function pg_temp.claim(job uuid) returns timestamptz language sql as $$
  select (c->>'claim')::timestamptz from public.ai_song_claim(job) c
$$;
-- Queued, through the gate, accepted by the provider.
create function pg_temp.generating(n integer) returns uuid language plpgsql as $$
declare
  job uuid := pg_temp.queued(n);
  c timestamptz := pg_temp.claim(job);
begin
  perform public.ai_song_begin_submission(job, c);
  perform public.ai_song_record_submission(job, c, 'p-' || job::text, 0);
  return job;
end
$$;
-- A finished AI song with one stored version.
create function pg_temp.ready(n integer) returns uuid language plpgsql as $$
declare
  job uuid := pg_temp.generating(n);
  c timestamptz := pg_temp.claim(job);
begin
  perform public.ai_song_record_result(job, c, public.ai_song_reserve_result(job, c, 'a'), 'audio/mpeg', 3145728, 131.2);
  perform public.ai_song_finish(job, c, 'ready');
  return job;
end
$$;
-- A row in a given state, for the counting rules.
create function pg_temp.seed(n integer, st text, fail text default null, uploaded timestamptz default now(),
    sent timestamptz default null, provider_name text default 'suno', made timestamptz default now())
returns uuid language sql as $$
  insert into public.ai_song_jobs (user_id, request_id, status, failure, provider, platform, consent_version,
    style_preset, style_label, style_prompt, instrumental, source_format, source_bytes, source_seconds,
    created_at, upload_url_expires_at, uploaded_at, submit_started_at, finished_at, next_check_at)
  values (pg_temp.u(n), gen_random_uuid(), st, fail, provider_name, 'ios', 1, 'lofi', 'Lo-fi', 'lo-fi', true,
    'wav', 7497644, 42.5, made, made + interval '11 minutes', uploaded, sent,
    case when st in ('ready', 'failed') then now() end, case when st in ('queued', 'generating') then now() end)
  returning id
$$;
create function pg_temp.job(id uuid) returns public.ai_song_jobs language sql as $$
  select j from public.ai_song_jobs j where j.id = $1
$$;
-- HTTP calls pg_net has queued since this test began. Null if its queue cannot be read here.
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
create function pg_temp.store_worker_secrets() returns boolean language plpgsql as $$
begin
  perform vault.create_secret('http://127.0.0.1:1/functions/v1/ai-songs-worker', 'ai_song_worker_url');
  perform vault.create_secret('test-worker-secret', 'ai_song_worker_secret');
  return true;
exception when others then
  return false;
end
$$;

-- ============================================================ 1. the shipped state
select is((select row(enabled, provider, allow_vocals, requires_plus, tester_ids = '{}', paused_reason is null)::text
             from public.ai_song_settings),
          '(f,none,f,f,t,t)', 'ships switched off, with no provider, no vocals and no testers');
select is((select count(*) from public.ai_song_settings), 1::bigint, 'there is exactly one settings row');
select throws_ok($$ insert into public.ai_song_settings (id) values (false) $$, '23514', null,
                 'a second settings row cannot exist');

set local role anon;
select is(public.ai_song_status('ios', 44, 1, 'US'),
          '{"contract": 1, "available": false, "signed_in": false, "library": false}'::jsonb,
          'signed out, the shipped answer is the four-key "not available" object');
select is(public.ai_song_status('android', 12, 1, null),
          '{"contract": 1, "available": false, "signed_in": false, "library": false}'::jsonb,
          'and the same on Android');
reset role;

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"a1500000-0000-0000-0000-000000000001","role":"authenticated"}', true);
select is(public.ai_song_status('ios', 44, 1, 'US') - '{consent,allowance,daily_resets_at,source,style,copy}'::text[],
          '{"contract": 1, "available": false, "signed_in": true, "library": false, "requires_plus": false,
            "free_remaining": 0, "plus_active": false, "daily_capacity": "open", "active_job": null, "vocals": false, "save": true, "share": true,
            "poll_seconds": 5}'::jsonb,
          'signed in on iOS, the shipped answer says not available');
select is(public.ai_song_status('android', 12, 1, 'US')->>'available', 'false', 'and not available on Android');
reset role;
select pg_temp.sign_in(null);

select pg_temp.consent(1);
select is(pg_temp.refusal(1, dry => false), 'AI_SONG_UNAVAILABLE', 'nothing can be reserved while it is off');
select is((select count(*) from public.ai_song_jobs), 0::bigint, 'and no job row exists');
select lives_ok($$ select ai_song_internal.kick_worker() $$, 'the scheduler runs in the shipped state');
select is(pg_temp.http_calls(), 0::bigint, 'and makes no HTTP call');
select is((select count(*) from cron.job where jobname = 'advance-ai-song-jobs' and schedule = '* * * * *'),
          1::bigint, 'the scheduler is registered once, every minute');
delete from public.ai_song_consents;

-- ============================================================ 2. client roles
select is((select count(*) from pg_class c join pg_namespace n on n.oid = c.relnamespace
            where c.relrowsecurity and ((n.nspname = 'public' and c.relname in (
              'ai_song_settings', 'ai_song_consent_texts', 'ai_song_presets', 'ai_song_consents', 'ai_song_jobs',
              'ai_song_results', 'ai_song_reports', 'ai_song_plus_checks'))
              or (n.nspname = 'ai_song_internal' and c.relname = 'blocked_patterns'))),
          9::bigint, 'row level security is on for every AI song table');
select is((select count(*) from pg_policies where tablename like 'ai_song_%' or schemaname = 'ai_song_internal'),
          0::bigint, 'and no policy opens any of them to clients');

set local role anon;
select throws_ok($$ select * from public.ai_song_settings $$, '42501', null, 'guests cannot read the settings');
select throws_ok($$ select * from public.ai_song_consent_texts $$, '42501', null, 'guests cannot read disclosure texts');
select throws_ok($$ select * from public.ai_song_presets $$, '42501', null, 'guests cannot read presets');
select throws_ok($$ select * from public.ai_song_consents $$, '42501', null, 'guests cannot read agreements');
select throws_ok($$ select * from public.ai_song_jobs $$, '42501', null, 'guests cannot read jobs');
select throws_ok($$ select * from public.ai_song_results $$, '42501', null, 'guests cannot read results');
select throws_ok($$ select * from public.ai_song_reports $$, '42501', null, 'guests cannot read reports');
select throws_ok($$ select * from public.ai_song_plus_checks $$, '42501', null, 'guests cannot read membership lookups');
select throws_ok($$ select public.ai_song_accept_terms(1, 'ios') $$, '42501', null, 'guests cannot agree');
select throws_ok($$ select public.ai_song_withdraw_consent() $$, '42501', null, 'guests cannot withdraw');
select throws_ok($$ select public.ai_song_get('a1500000-0000-0000-0000-000000000001', gen_random_uuid()) $$,
                 '42501', null, 'guests cannot call a service function');
select throws_ok($$ select * from public.ai_song_claim() $$, '42501', null, 'guests cannot claim jobs');
reset role;

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"a1500000-0000-0000-0000-000000000002","role":"authenticated"}', true);
select throws_ok($$ select * from public.ai_song_settings $$, '42501', null, 'members cannot read the settings');
select throws_ok($$ update public.ai_song_settings set enabled = true $$, '42501', null, 'members cannot switch it on');
select throws_ok($$ select * from public.ai_song_consent_texts $$, '42501', null, 'members cannot read disclosure texts');
select throws_ok($$ select * from public.ai_song_presets $$, '42501', null, 'members cannot read presets');
select throws_ok($$ select * from public.ai_song_consents $$, '42501', null, 'members cannot read agreements');
select throws_ok($$ insert into public.ai_song_consents (user_id, action, version, text_sha256)
                    values (auth.uid(), 'accepted', 1, 'x') $$, '42501', null, 'members cannot write agreements directly');
select throws_ok($$ select * from public.ai_song_jobs $$, '42501', null, 'members cannot read jobs');
select throws_ok($$ insert into public.ai_song_jobs (user_id, request_id, provider, platform, consent_version, style_label,
                      instrumental, source_format, source_bytes, source_seconds, upload_url_expires_at)
                    values (auth.uid(), gen_random_uuid(), 'fake', 'ios', 1, 'Lo-fi', true, 'wav', 5000, 10, now()) $$,
                 '42501', null, 'members cannot insert jobs');
select throws_ok($$ update public.ai_song_jobs set status = 'ready' $$, '42501', null, 'members cannot change jobs');
select throws_ok($$ delete from public.ai_song_jobs $$, '42501', null, 'members cannot delete jobs');
select throws_ok($$ select * from public.ai_song_results $$, '42501', null, 'members cannot read results');
select throws_ok($$ select * from public.ai_song_reports $$, '42501', null, 'members cannot read reports');
select throws_ok($$ select * from public.ai_song_plus_checks $$, '42501', null, 'members cannot read membership lookups');
select throws_ok($$ select * from ai_song_internal.blocked_patterns $$, '42501', null, 'members cannot read the block list');
select throws_ok($$ select ai_song_internal.finish(gen_random_uuid(), 'ready', null) $$, '42501', null,
                 'members cannot reach the internal functions');
select throws_ok($$ select public.ai_song_reserve(auth.uid(), gen_random_uuid(), 'ios', 44, 1, 'US', 'lofi', null, true,
                      'draft', null, 'wav', 7497644, 42.5) $$, '42501', null, 'members cannot call ai_song_reserve');
select throws_ok($$ select public.ai_song_mark_uploaded(auth.uid(), gen_random_uuid(), true, 42.5) $$, '42501', null,
                 'members cannot call ai_song_mark_uploaded');
select throws_ok($$ select public.ai_song_begin_submission(gen_random_uuid(), now()) $$, '42501', null,
                 'members cannot call ai_song_begin_submission');
select throws_ok($$ select public.ai_song_get(auth.uid(), gen_random_uuid()) $$, '42501', null,
                 'members cannot call ai_song_get');
select throws_ok($$ select public.ai_song_list(auth.uid(), 20, null, null) $$, '42501', null,
                 'members cannot call ai_song_list');
select throws_ok($$ select public.ai_song_delete(auth.uid(), gen_random_uuid()) $$, '42501', null,
                 'members cannot call ai_song_delete');
select throws_ok($$ select public.ai_song_report(auth.uid(), gen_random_uuid(), 1, 'other', null) $$, '42501', null,
                 'members cannot call ai_song_report');
select throws_ok($$ select public.ai_song_plus_begin(auth.uid()) $$, '42501', null, 'members cannot call ai_song_plus_begin');
select throws_ok($$ select public.ai_song_plus_confirm(auth.uid()) $$, '42501', null,
                 'members cannot call ai_song_plus_confirm');
select throws_ok($$ select * from public.ai_song_claim() $$, '42501', null, 'members cannot call ai_song_claim');
select throws_ok($$ select public.ai_song_record_submission(gen_random_uuid(), now(), 'p', 0) $$, '42501', null,
                 'members cannot call ai_song_record_submission');
select throws_ok($$ select public.ai_song_release(gen_random_uuid(), now(), 0) $$, '42501', null,
                 'members cannot call ai_song_release');
select throws_ok($$ select public.ai_song_reserve_result(gen_random_uuid(), now(), 'a') $$, '42501', null,
                 'members cannot call ai_song_reserve_result');
select throws_ok($$ select public.ai_song_record_result(gen_random_uuid(), now(), 1, 'audio/mpeg', 10, 1) $$, '42501', null,
                 'members cannot call ai_song_record_result');
select throws_ok($$ select public.ai_song_finish(gen_random_uuid(), now(), 'failed', 'timeout') $$, '42501', null,
                 'members cannot call ai_song_finish');
select throws_ok($$ select public.ai_song_pause('x') $$, '42501', null, 'members cannot call ai_song_pause');
select throws_ok($$ select public.ai_song_sweep() $$, '42501', null, 'members cannot call ai_song_sweep');
select throws_ok($$ select public.ai_song_swept(array[gen_random_uuid()], 'all') $$, '42501', null,
                 'members cannot call ai_song_swept');
reset role;
select pg_temp.sign_in(null);

-- ============================================================ 3. availability
create function pg_temp.avail(n integer, platform text default 'ios', build integer default 44,
                              contract integer default 1, region text default 'US') returns text language sql as $$
  select pg_temp.sign_in(n);
  select public.ai_song_status(platform, build, contract, region)->>'available'
$$;

select pg_temp.open_settings();
select is(pg_temp.avail(null), 'true', 'enabled with the real provider: open to a signed-out caller');
select is(pg_temp.avail(1), 'true', 'and to a signed-in one');

update public.ai_song_settings set provider = 'fake', tester_ids = array[pg_temp.u(2)];
select is(pg_temp.avail(2), 'true', 'the fake provider serves a tester');
select is(pg_temp.avail(1), 'false', 'the fake provider never serves anyone else, even while enabled');
select is(pg_temp.avail(null), 'false', 'and never a signed-out caller');

update public.ai_song_settings set enabled = false, provider = 'suno';
select is(pg_temp.avail(2), 'true', 'a tester can use the real provider while the feature is off');
select is(pg_temp.avail(1), 'false', 'nobody else can');

update public.ai_song_settings set provider = 'none', enabled = true;
select is(pg_temp.avail(2), 'false', 'with no provider nobody is available, testers included');

select pg_temp.open_settings();
update public.ai_song_settings set tester_ids = array[pg_temp.u(3)];
insert into moderation_internal.bans (user_id) values (pg_temp.u(3)), (pg_temp.u(4));
select is(pg_temp.avail(4), 'false', 'a banned account is not available');
select is(pg_temp.avail(3), 'false', 'not even when it is a tester');
delete from moderation_internal.bans where user_id in (pg_temp.u(3), pg_temp.u(4));
select is(pg_temp.avail(4), 'true', 'and is again once the ban is lifted');

select pg_temp.open_settings();
update public.ai_song_settings set ios_enabled = false;
select is(pg_temp.avail(1, 'ios'), 'false', 'the iOS switch hides it on iOS');
select is(pg_temp.avail(1, 'android'), 'true', 'and leaves Android alone');
update public.ai_song_settings set ios_enabled = true, android_enabled = false;
select is(pg_temp.avail(1, 'android'), 'false', 'the Android switch hides it on Android');

select pg_temp.open_settings();
update public.ai_song_settings set min_ios_build = 50;
select is(pg_temp.avail(1, 'ios', 49), 'false', 'a build below the minimum sees nothing');
select is(pg_temp.avail(1, 'ios', 50), 'true', 'the minimum build is supported');
select is(pg_temp.avail(1, 'android', 1), 'true', 'the iOS minimum does not apply to Android');

select pg_temp.open_settings();
update public.ai_song_settings set blocked_regions = array['US', 'DE'];
select is(pg_temp.avail(1, region => 'US'), 'false', 'a blocked region sees nothing');
select is(pg_temp.avail(1, region => 'de'), 'false', 'whatever the letter case');
select is(pg_temp.avail(1, region => 'CA'), 'true', 'other regions are open');
select is(pg_temp.avail(1, region => null), 'true', 'and so is an unknown region');

select pg_temp.open_settings();
select is(pg_temp.avail(1, contract => 0), 'false', 'contract 0 is not served');
select is(pg_temp.avail(1, contract => 2), 'false', 'contract 2 is not served yet');
select is(pg_temp.avail(1, platform => 'web'), 'false', 'an unknown platform is not served');

update public.ai_song_settings set paused_reason = 'breaker', paused_at = now(), tester_ids = array[pg_temp.u(2)];
select is(pg_temp.avail(1), 'false', 'a pause closes the public path');
select is(pg_temp.avail(null), 'false', 'for signed-out callers too');
select is(pg_temp.avail(2), 'true', 'and leaves the tester path open');

-- ============================================================ 4. the shapes of ai_song_status
select pg_temp.open_settings();
update public.ai_song_settings set enabled = false;
select pg_temp.sign_in(null);
select is(pg_temp.status(), '{"contract": 1, "available": false, "signed_in": false, "library": false}'::jsonb,
          'signed out and off: exactly four keys');
select is(pg_temp.status(null, null, null, null),
          '{"contract": 1, "available": false, "signed_in": false, "library": false}'::jsonb,
          'null arguments answer "not available" without raising');
select pg_temp.open_settings();
select is(pg_temp.status('windows', -5, 99, 'not a region'),
          '{"contract": 1, "available": false, "signed_in": false, "library": false}'::jsonb,
          'nonsense arguments answer "not available" without raising');
select is(pg_temp.keys(pg_temp.status()),
          'available,contract,copy,daily_capacity,daily_resets_at,library,signed_in,source',
          'signed out and on: exactly eight keys');
select is(pg_temp.status()->'source',
          '{"format": "wav", "content_type": "audio/wav", "min_seconds": 6, "max_seconds": 60, "max_bytes": 12582912}'::jsonb,
          'the WAV source limits');
update public.ai_song_settings set source_format = 'm4a';
select is(pg_temp.status()->'source',
          '{"format": "m4a", "content_type": "audio/mp4", "min_seconds": 6, "max_seconds": 60, "max_bytes": 5242880}'::jsonb,
          'the M4A source limits');
update public.ai_song_settings set source_format = 'wav';

select pg_temp.sign_in(1);
select is(pg_temp.keys(pg_temp.status()),
          'active_job,allowance,available,consent,contract,copy,daily_capacity,daily_resets_at,free_remaining,library,plus_active,poll_seconds,requires_plus,save,share,signed_in,source,style,vocals',
          'signed in: exactly the nineteen keys of the contract');
select is(pg_temp.keys(pg_temp.status(contract => 2)), pg_temp.keys(pg_temp.status()),
          'signed in and not available: the same keys');
select is(pg_temp.keys(pg_temp.status()->'consent'), 'accepted,accepted_at,agree,body,links,title,version', 'the consent keys');
select is(pg_temp.keys(pg_temp.status()->'allowance'), 'limit,remaining,resets_at,used', 'the allowance keys');
select is(pg_temp.keys(pg_temp.status()->'style'), 'presets,text_max,text_min', 'the style keys');
select is(pg_temp.keys(pg_temp.status()->'copy'),
          'button_note,create_note,file_suffix,label,plus_note,rights_note,send_note,share_text,vocals_note,waiting_note',
          'the ten copy strings');
select is(pg_temp.status()->'copy'->>'label', 'AI-generated · Made with Suno', 'results are labelled and credited');
select is((pg_temp.status()->'consent'->>'version')::int, 1, 'the disclosure starts at version 1');
select is(jsonb_array_length(pg_temp.status()->'consent'->'body'), 7, 'the disclosure has seven paragraphs');
select matches(pg_temp.status()->>'daily_resets_at', '^\d{4}-\d{2}-\d{2}T00:00:00\.000Z$',
               'timestamps are UTC with milliseconds and Z');
select is((pg_temp.status()->>'daily_resets_at')::timestamptz,
          date_trunc('day', now() at time zone 'UTC') at time zone 'UTC' + interval '1 day',
          'the day resets at the next UTC midnight');
select is((pg_temp.status()->'allowance'->>'resets_at')::timestamptz,
          date_trunc('month', now() at time zone 'UTC') at time zone 'UTC' + interval '1 month',
          'the allowance resets at the first instant of the next UTC month');
select is((select string_agg(p->>'id', ',' order by ord)
             from jsonb_array_elements(pg_temp.status()->'style'->'presets') with ordinality as t(p, ord)),
          'lofi,pop,rock,house,synthwave,acoustic,cinematic,ambient', 'the eight presets arrive in their order');
select is(pg_temp.keys(pg_temp.status()->'style'->'presets'->0), 'id,label', 'a preset shows its id and label, not its prompt');
update public.ai_song_presets set enabled = false where id = 'rock';
update public.ai_song_presets set position = 0 where id = 'ambient';
select is((select string_agg(p->>'id', ',' order by ord)
             from jsonb_array_elements(pg_temp.status()->'style'->'presets') with ordinality as t(p, ord)),
          'ambient,lofi,pop,house,synthwave,acoustic,cinematic', 'retired presets vanish and positions reorder');
update public.ai_song_presets set enabled = true where id = 'rock';
update public.ai_song_presets set position = 8 where id = 'ambient';
update public.ai_song_settings set allow_vocals = true, allow_save = false, allow_share = false, requires_plus = true,
  poll_seconds = 9;
select is(pg_temp.status() - '{consent,allowance,daily_resets_at,source,style,copy,contract,signed_in,library,active_job,daily_capacity,available}'::text[],
          '{"requires_plus": true, "free_remaining": 1, "plus_active": false, "vocals": true, "save": false, "share": false, "poll_seconds": 9}'::jsonb,
          'the owner switches reach the apps');

-- ============================================================ 5. consent
select pg_temp.open_settings();
delete from public.ai_song_consents;
set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"a1500000-0000-0000-0000-000000000001","role":"authenticated"}', true);
select throws_ok($$ select public.ai_song_accept_terms(2, 'ios') $$, '22023', 'CONSENT_VERSION',
                 'agreeing to a version that is not current is refused');
select is(pg_temp.keys(public.ai_song_accept_terms(1, 'ios')), 'accepted,accepted_at,version', 'agreeing answers three keys');
select is(public.ai_song_accept_terms(1, 'android') - 'accepted_at', '{"version": 1, "accepted": true}'::jsonb,
          'agreeing again answers the same');
select is(public.ai_song_status('ios', 44, 1, 'US')->'consent'->>'accepted', 'true', 'the status shows the agreement');
reset role;
select is((select count(*) from public.ai_song_consents where user_id = pg_temp.u(1)), 1::bigint,
          'agreeing twice records one event');
select is((select platform from public.ai_song_consents where user_id = pg_temp.u(1)), 'ios', 'with the first platform');
select is((select text_sha256 from public.ai_song_consents where user_id = pg_temp.u(1)),
          (select ai_song_internal.consent_hash(consent_text) from public.ai_song_settings),
          'and the hash of the text that was in force');
select pg_temp.sign_in(1);
select is(pg_temp.status()->'consent'->>'accepted_at',
          (select to_char(created_at at time zone 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.MS"Z"')
             from public.ai_song_consents where user_id = pg_temp.u(1)),
          'accepted_at is the time of the agreement');
select is((select count(*) from public.ai_song_consent_texts), 1::bigint, 'the shipped text is on record');

-- A correction that keeps the version: a new text row, the old agreement stays valid.
update public.ai_song_settings set consent_text = jsonb_set(consent_text, '{title}', '"Before your first AI song"');
select is((select count(*) from public.ai_song_consent_texts where version = 1), 2::bigint,
          'changing the text records the new text');
select is(pg_temp.status()->'consent'->>'accepted', 'true', 'a correction within a version keeps agreements');
select is(pg_temp.status()->'consent'->>'title', 'Before your first AI song', 'the apps get the corrected text');

-- A new version asks everyone again.
update public.ai_song_settings set consent_version = 2;
select is((select count(*) from public.ai_song_consent_texts where version = 2), 1::bigint,
          'raising the version records the text under it');
select is(pg_temp.status()->'consent'->'accepted', 'false'::jsonb, 'after a version bump the agreement no longer counts');
select is(pg_temp.status()->'consent'->'accepted_at', 'null'::jsonb, 'and accepted_at is null');
select is(pg_temp.refusal(1), 'CONSENT_REQUIRED', 'so nothing can be reserved until the player agrees again');
select throws_ok($$ select public.ai_song_accept_terms(1, 'ios') $$, '22023', 'CONSENT_VERSION',
                 'the old version can no longer be agreed to');
select lives_ok($$ select public.ai_song_accept_terms(2, 'watch') $$, 'the new version can');
select is((select row(action, version, platform is null)::text from public.ai_song_consents
            where user_id = pg_temp.u(1) order by id desc limit 1), '(accepted,2,t)',
          'a second event is appended; an unknown platform is not stored');
select is((select c.text_sha256 from public.ai_song_consents c where c.user_id = pg_temp.u(1) order by c.id desc limit 1),
          (select t.text_sha256 from public.ai_song_consent_texts t
            where t.version = 2 and t.body = (select consent_text from public.ai_song_settings)),
          'the new agreement carries the hash of the text on record');

select lives_ok($$ select public.ai_song_withdraw_consent() $$, 'permission can be withdrawn');
select lives_ok($$ select public.ai_song_withdraw_consent() $$, 'withdrawing twice is harmless');
select is((select string_agg(action || ':' || version, ',' order by id) from public.ai_song_consents
            where user_id = pg_temp.u(1)), 'accepted:1,accepted:2,withdrawn:2', 'events are append-only');
select is(pg_temp.status()->'consent'->'accepted', 'false'::jsonb, 'after withdrawing, the status asks again');
select is(pg_temp.refusal(1), 'CONSENT_REQUIRED', 'and nothing can be reserved');
select lives_ok($$ select public.ai_song_accept_terms(2, 'ios') $$, 'agreeing again after withdrawing');
select is(pg_temp.refusal(1), 'ok', 'reopens the feature for that player');
update public.ai_song_settings set consent_version = 1;
delete from public.ai_song_consents;

-- ============================================================ 6. reservation refusals, in order
select pg_temp.open_settings();
select pg_temp.consent(1);
select throws_ok($$ select public.ai_song_reserve(null, gen_random_uuid(), 'ios', 44, 1, 'US', 'lofi', null, true,
                      'draft', null, 'wav', 7497644, 42.5) $$, 'P0001', 'BAD_REQUEST', 'a reservation needs an account');
select throws_ok($$ select public.ai_song_reserve(pg_temp.u(1), null, 'ios', 44, 1, 'US', 'lofi', null, true,
                      'draft', null, 'wav', 7497644, 42.5) $$, 'P0001', 'BAD_REQUEST', 'and a request id');

-- Each call below breaks the rule under test and every later rule it can; the first one answers.
update public.ai_song_settings set min_contract = 2, enabled = false;
select is(pg_temp.refusal(20, preset => 'nope', instrumental => false, fmt => 'm4a', bytes => 1, seconds => 1),
          'UPDATE_REQUIRED', 'a retired contract is the first refusal');
select pg_temp.open_settings();
update public.ai_song_settings set enabled = false;
select is(pg_temp.refusal(20, preset => 'nope', instrumental => false, fmt => 'm4a', bytes => 1, seconds => 1),
          'AI_SONG_UNAVAILABLE', 'then: the feature is not available to this caller');
select pg_temp.open_settings();
select is(pg_temp.refusal(1, region => 'US', build => 44, platform => 'web'), 'AI_SONG_UNAVAILABLE',
          'an unsupported platform is "not available"');
select is(pg_temp.refusal(20, preset => 'nope', instrumental => false, fmt => 'm4a', bytes => 1, seconds => 1),
          'PROFILE_REQUIRED', 'then: no finished profile');
select is(pg_temp.refusal(2, preset => 'nope', instrumental => false, fmt => 'm4a', bytes => 1, seconds => 1),
          'CONSENT_REQUIRED', 'then: no agreement');
select is(pg_temp.refusal(1, preset => 'nope', instrumental => false, fmt => 'm4a', bytes => 1, seconds => 1),
          'VOCALS_UNAVAILABLE', 'then: vocals while they are switched off');
select is(pg_temp.refusal(1, instrumental => null), 'VOCALS_UNAVAILABLE', 'a missing instrumental flag is refused the same way');
select is(pg_temp.refusal(1, preset => 'nope', fmt => 'm4a', bytes => 1, seconds => 1),
          'SOURCE_FORMAT', 'then: a format the server did not ask for');
select is(pg_temp.refusal(1, preset => 'nope', kind => 'post', bytes => 1, seconds => 1),
          'SOURCE_FORMAT', 'or a source kind other than a draft');
select is(pg_temp.refusal(1, preset => 'nope', bytes => 1023, seconds => 1), 'SOURCE_TOO_LARGE', 'then: a file under 1024 bytes');
select is(pg_temp.refusal(1, preset => 'nope', bytes => 12582913, seconds => 1), 'SOURCE_TOO_LARGE', 'or over 12 MiB');
select is(pg_temp.refusal(1, bytes => null), 'SOURCE_TOO_LARGE', 'or with no size');
select is(pg_temp.refusal(1, bytes => 1024), 'ok', '1024 bytes is accepted');
select is(pg_temp.refusal(1, bytes => 12582912), 'ok', '12 MiB is accepted');
select is(pg_temp.refusal(1, preset => 'nope', seconds => 5.74), 'SOURCE_TOO_SHORT', 'then: shorter than the minimum less a quarter second');
select is(pg_temp.refusal(1, seconds => null), 'SOURCE_TOO_SHORT', 'or with no length');
select is(pg_temp.refusal(1, seconds => 5.75), 'ok', 'the minimum less a quarter second is accepted');
select is(pg_temp.refusal(1, preset => 'nope', seconds => 61.01), 'SOURCE_TOO_LONG', 'then: longer than the maximum plus a second');
select is(pg_temp.refusal(1, seconds => 61.0), 'ok', 'the maximum plus a second is accepted');
update public.ai_song_settings set source_format = 'm4a';
select is(pg_temp.refusal(1, fmt => 'm4a', bytes => 5242881), 'SOURCE_TOO_LARGE', 'M4A is limited to 5 MiB');
select is(pg_temp.refusal(1, fmt => 'm4a', bytes => 5242880), 'ok', '5 MiB of M4A is accepted');
select is(pg_temp.refusal(1, fmt => 'wav'), 'SOURCE_FORMAT', 'and WAV is refused while the server asks for M4A');
update public.ai_song_settings set source_format = 'wav';

select is(pg_temp.refusal(1, preset => 'nope'), 'STYLE_INVALID', 'then: an unknown preset');
select is(pg_temp.refusal(1, preset => 'lofi', txt => 'dreamy synth pop'), 'STYLE_INVALID', 'or both a preset and own text');
select is(pg_temp.refusal(1, preset => null, txt => null), 'STYLE_INVALID', 'or neither');
update public.ai_song_presets set enabled = false where id = 'rock';
select is(pg_temp.refusal(1, preset => 'rock'), 'STYLE_INVALID', 'or a retired preset');
update public.ai_song_presets set enabled = true where id = 'rock';
select is(pg_temp.refusal(1, preset => null, txt => 'ab'), 'STYLE_INVALID', 'own text of 2 characters is too short');
select is(pg_temp.refusal(1, preset => null, txt => 'abc'), 'ok', '3 characters are enough');
select is(pg_temp.refusal(1, preset => null, txt => repeat('a', 120)), 'ok', '120 characters are accepted');
select is(pg_temp.refusal(1, preset => null, txt => repeat('a', 121)), 'STYLE_INVALID', '121 are too many');

select is(pg_temp.refusal(1, preset => null, txt => 'dreamy synth pop'), 'ok', 'an ordinary description passes the block list');
select is(pg_temp.refusal(1, preset => null, txt => 'in the style of someone famous'), 'STYLE_BLOCKED', 'imitation phrases are blocked');
select is(pg_temp.refusal(1, preset => null, txt => 'stylish funk with brass'), 'ok', 'but not words that merely contain them');
select is(pg_temp.refusal(1, preset => null, txt => 'ballad sung by a famous tenor'), 'STYLE_BLOCKED', 'voice requests are blocked');
select is(pg_temp.refusal(1, preset => null, txt => 'soft choir and warm vocals'), 'ok', 'while ordinary vocal words pass');
select is(pg_temp.refusal(1, preset => null, txt => 'the beatles'), 'STYLE_BLOCKED', 'well-known artists are blocked');
select is(pg_temp.refusal(1, preset => null, txt => 'The   BEATLES, but slower'), 'STYLE_BLOCKED', 'whatever the case and spacing');
select is(pg_temp.refusal(1, preset => null, txt => 'ｔｈｅ ｂｅａｔｌｅｓ'), 'STYLE_BLOCKED', 'or the width of the letters');
select is(pg_temp.refusal(1, preset => null, txt => 'beat heavy'), 'ok', 'but "beat heavy" is fine');
select is(pg_temp.refusal(1, preset => null, txt => 'sexy saxophone'), 'STYLE_BLOCKED', 'sexual requests are blocked');
select is(pg_temp.refusal(1, preset => null, txt => 'smooth saxophone'), 'ok', 'a saxophone is fine');
select is(pg_temp.refusal(1, preset => null, txt => 'murder ballad'), 'STYLE_BLOCKED', 'violent requests are blocked');
select is(pg_temp.refusal(1, preset => null, txt => 'dark folk ballad'), 'ok', 'a dark ballad is fine');
select is(pg_temp.refusal(1, preset => null, txt => 'like www.example.com'), 'STYLE_BLOCKED', 'links are blocked by the comment filter');
select is(pg_temp.refusal(1, preset => null, txt => 'kys energy'), 'STYLE_BLOCKED', 'and so is what the comment filter already blocks');
insert into ai_song_internal.blocked_patterns values ('\m(zzgrindcore)\M');
select is(pg_temp.refusal(1, preset => null, txt => 'fast zzgrindcore'), 'STYLE_BLOCKED', 'the owner can add rows without a deploy');
delete from ai_song_internal.blocked_patterns where pattern = '\m(zzgrindcore)\M';

-- From here the refusals depend on the caller's other jobs. Every later limit is exhausted too.
update public.ai_song_settings set hourly_attempts = 1, monthly_allowance = 0, daily_global_cap = 0;
select pg_temp.seed(1, 'queued');
select is(pg_temp.refusal(1), 'ANOTHER_IN_PROGRESS', 'then: an AI song already queued');
update public.ai_song_jobs set status = 'generating';
select is(pg_temp.refusal(1), 'ANOTHER_IN_PROGRESS', 'or being generated');
update public.ai_song_jobs set status = 'ready', finished_at = now(), next_check_at = null;
select is(pg_temp.refusal(1), 'RATE_LIMITED', 'then: too many reservations in the last hour');
update public.ai_song_jobs set created_at = now() - interval '61 minutes';
select is(pg_temp.refusal(1), 'ALLOWANCE_USED', 'then: the month is used up (an hour later the rate limit has passed)');
update public.ai_song_settings set monthly_allowance = 5;
select is(pg_temp.refusal(1), 'DAILY_CAP', 'last: today is full');
update public.ai_song_settings set daily_global_cap = 2;
select is(pg_temp.refusal(1), 'ok', 'with every rule met the reservation goes through');
update public.ai_song_settings set hourly_attempts = 2;
update public.ai_song_jobs set created_at = now();
select is(pg_temp.refusal(1), 'ok', 'one reservation in the hour leaves room under a limit of two');
select pg_temp.seed(1, 'failed', 'canceled', uploaded => null);
select is(pg_temp.refusal(1), 'RATE_LIMITED', 'failed reservations count towards the hourly limit');
delete from public.ai_song_jobs;

-- ============================================================ 7. replay and dry run
select pg_temp.open_settings();
select is(pg_temp.reserve(1, pg_temp.rid(1), dry => true),
          '{"replayed": false, "dry_run": true, "provider": "suno", "requires_plus": false, "plus_counts_promotional": false,
            "free_remaining": 0}'::jsonb,
          'a dry run answers what the handler needs');
select is((select count(*) from public.ai_song_jobs), 0::bigint, 'and writes nothing');
select is(pg_temp.keys(pg_temp.reserve(1, pg_temp.rid(1))), 'dry_run,job,replayed,source', 'a reservation answers the job');
select is(pg_temp.reserve(1, pg_temp.rid(1), dry => true)->>'replayed', 'true', 'a dry run finds the existing reservation');
select is((select row(status, provider, style_label, style_prompt, source_bytes, uploaded_at is null)::text
             from public.ai_song_jobs where request_id = pg_temp.rid(1)),
          '(awaiting_upload,suno,Lo-fi,"lo-fi hip hop, mellow, warm tape, dusty drums, relaxed",7497644,t)',
          'the reservation stores the preset''s prompt and holds nothing yet');
update public.ai_song_jobs set upload_url_expires_at = now() - interval '5 minutes';
select is(pg_temp.reserve(1, pg_temp.rid(1), dry => true)->'job'->>'id',
          (select id::text from public.ai_song_jobs where request_id = pg_temp.rid(1)), 'a dry-run replay names the same job');
select ok((select upload_url_expires_at < now() from public.ai_song_jobs where request_id = pg_temp.rid(1)),
          'and does not restamp the link expiry');
select is(pg_temp.reserve(1, pg_temp.rid(1), preset => 'nope', bytes => 1, seconds => 1, fmt => 'm4a'),
          jsonb_build_object('replayed', true, 'dry_run', false,
            'job', ai_song_internal.job_json(pg_temp.job((select id from public.ai_song_jobs where request_id = pg_temp.rid(1)))),
            'source', '{"format": "wav", "bytes": 7497644}'::jsonb),
          'a replay returns the same job and ignores the request''s other values');
select is((select count(*) from public.ai_song_jobs), 1::bigint, 'a replay never reserves twice');
select is((select upload_url_expires_at from public.ai_song_jobs where request_id = pg_temp.rid(1)),
          now() + interval '11 minutes', 'a replay restamps the link expiry, because a new link is about to be signed');
update public.ai_song_settings set enabled = false;
select is(pg_temp.reserve(1, pg_temp.rid(1))->>'replayed', 'true', 'a replay answers even after the feature was switched off');
select pg_temp.open_settings();
select pg_temp.consent(2);
select isnt(pg_temp.reserve(2, pg_temp.rid(1))->'job'->>'id',
            (select id::text from public.ai_song_jobs where request_id = pg_temp.rid(1) and user_id = pg_temp.u(1)),
            'the same request id from another account is another job');
select public.ai_song_delete(pg_temp.u(1), (select id from public.ai_song_jobs where request_id = pg_temp.rid(1) and user_id = pg_temp.u(1)));
select is(pg_temp.refusal(1, pg_temp.rid(1), dry => false), 'NOT_FOUND', 'a replay of a deleted job is refused');
delete from public.ai_song_jobs;

-- ============================================================ 8. an abandoned reservation
select pg_temp.reserve(1, pg_temp.rid(10));
select is(pg_temp.refusal(1, pg_temp.rid(11), preset => 'nope', dry => false), 'STYLE_INVALID', 'a refused reservation');
select is((select status from public.ai_song_jobs where request_id = pg_temp.rid(10)), 'awaiting_upload',
          'leaves the earlier one open');
select pg_temp.reserve(1, pg_temp.rid(12));
select is((select row(status, failure, finished_at is not null)::text from public.ai_song_jobs where request_id = pg_temp.rid(10)),
          '(failed,canceled,t)', 'the next reservation cancels an abandoned upload');
select is((select count(*) from public.ai_song_jobs where user_id = pg_temp.u(1) and status = 'awaiting_upload'), 1::bigint,
          'so at most one reservation per account is open');
delete from public.ai_song_jobs;

-- ============================================================ 9. the month
update public.ai_song_settings set monthly_allowance = 2, failure_slack = 1;
select pg_temp.sign_in(1);
select pg_temp.reserve(1);
select is((pg_temp.status()->'allowance') - 'resets_at', '{"limit": 2, "used": 0, "remaining": 2}'::jsonb,
          'a reservation alone counts for nothing');
delete from public.ai_song_jobs;

select pg_temp.seed(1, 'failed', 'source_invalid', uploaded => null);
select pg_temp.seed(1, 'failed', 'daily_cap', uploaded => null);
select pg_temp.seed(1, 'failed', 'unavailable', sent => null);
select is((pg_temp.status()->'allowance') - 'resets_at', '{"limit": 2, "used": 0, "remaining": 2}'::jsonb,
          'jobs that failed before they were sent give their unit back');
select pg_temp.seed(1, 'ready', sent => now());
select is((pg_temp.status()->'allowance') - 'resets_at', '{"limit": 2, "used": 1, "remaining": 1}'::jsonb,
          'one finished AI song uses one unit');
select pg_temp.seed(1, 'failed', 'provider_error', sent => now());
select is((pg_temp.status()->'allowance') - 'resets_at', '{"limit": 2, "used": 1, "remaining": 1}'::jsonb,
          'a job that failed after it was sent frees its unit but counts as a try: min(2 - 1, 3 - 2)');
select is(pg_temp.refusal(1), 'ok', 'there is still room for one');
select pg_temp.seed(1, 'failed', 'rejected', sent => now());
select is((pg_temp.status()->'allowance') - 'resets_at', '{"limit": 2, "used": 1, "remaining": 0}'::jsonb,
          'the third try uses up the slack: min(2 - 1, 3 - 3)');
select is(pg_temp.refusal(1), 'ALLOWANCE_USED', 'and the next reservation is refused although only one AI song was made');
delete from public.ai_song_jobs;

select pg_temp.seed(1, 'ready', sent => now());
select pg_temp.seed(1, 'ready', sent => now());
select is((pg_temp.status()->'allowance') - 'resets_at', '{"limit": 2, "used": 2, "remaining": 0}'::jsonb,
          'two finished AI songs use the month');
select is(pg_temp.refusal(1), 'ALLOWANCE_USED', 'and the third is refused');
update public.ai_song_jobs set deleted_at = now(), objects_deleted_at = now();
select is((pg_temp.status()->'allowance'->>'used')::int, 2, 'deleting an AI song does not give it back');
select is(pg_temp.refusal(1), 'ALLOWANCE_USED', 'so it cannot be used to make more');
select is(pg_temp.refusal(2), 'ok', 'another account has its own month');
update public.ai_song_jobs set uploaded_at = ai_song_internal.month_start() - interval '1 second',
                               submit_started_at = ai_song_internal.month_start() - interval '1 second';
select is((pg_temp.status()->'allowance') - 'resets_at', '{"limit": 2, "used": 0, "remaining": 2}'::jsonb,
          'last month''s AI songs do not count');
delete from public.ai_song_jobs;
select pg_temp.seed(1, 'queued');
select pg_temp.seed(2, 'generating', sent => now());
select is((pg_temp.status()->'allowance'->>'used')::int, 1, 'an AI song in the making already counts');
select is(pg_temp.status()->'active_job'->>'id', (select id::text from public.ai_song_jobs where user_id = pg_temp.u(1)),
          'and is reported as the active job');
select is(pg_temp.keys(pg_temp.status()->'active_job'), 'created_at,id,source_id', 'with exactly three keys');
delete from public.ai_song_jobs;

-- ============================================================ 10. the day
select pg_temp.open_settings();
update public.ai_song_settings set daily_global_cap = 1;
select pg_temp.consent(3);
select pg_temp.reserve(1, pg_temp.rid(21));
select pg_temp.reserve(2, pg_temp.rid(22));
select is(ai_song_internal.day_count(), 0::bigint, 'reservations hold no place in the day');
select is(public.ai_song_mark_uploaded(pg_temp.u(1), (select id from public.ai_song_jobs where request_id = pg_temp.rid(21)), true, 42.5)->'job'->>'status',
          'queued', 'the first upload takes the day''s last place');
select is(public.ai_song_mark_uploaded(pg_temp.u(2), (select id from public.ai_song_jobs where request_id = pg_temp.rid(22)), true, 42.5) - 'job',
          '{"refusal": "DAILY_CAP"}'::jsonb, 'the second upload is refused');
select is((select row(status, failure, uploaded_at is null)::text from public.ai_song_jobs where request_id = pg_temp.rid(22)),
          '(failed,daily_cap,t)', 'and its job fails as daily_cap without ever counting');
select is(ai_song_internal.day_count(), 1::bigint, 'the day holds exactly its cap');
select pg_temp.sign_in(3);
select is(pg_temp.status()->>'daily_capacity', 'full', 'the status says today is full');
select is(pg_temp.status()->>'available', 'true', 'while the feature itself stays available');
select pg_temp.sign_in(null);
select is(pg_temp.status()->>'daily_capacity', 'full', 'signed-out callers see it too');
select is(pg_temp.refusal(3), 'DAILY_CAP', 'a new reservation is refused early');

update public.ai_song_jobs set status = 'failed', failure = 'provider_error', finished_at = now(), next_check_at = null,
                               submit_started_at = now() where request_id = pg_temp.rid(21);
select is(ai_song_internal.day_count(), 1::bigint, 'a job that failed after it was sent keeps its place');
update public.ai_song_jobs set submit_started_at = null where request_id = pg_temp.rid(21);
select is(ai_song_internal.day_count(), 0::bigint, 'a job that failed before it was sent gives its place back');
select pg_temp.seed(1, 'ready', uploaded => ai_song_internal.day_start() - interval '1 second', sent => now() - interval '1 day');
select is(ai_song_internal.day_count(), 0::bigint, 'yesterday''s AI songs do not count');
select pg_temp.sign_in(3);
select is(pg_temp.status()->>'daily_capacity', 'open', 'and the day is open again');
delete from public.ai_song_jobs;

-- ============================================================ 12. the upload check
select pg_temp.open_settings();
insert into public.device_tokens (token, user_id, environment) values
  (repeat('a1', 32), pg_temp.u(1), 'production'), (repeat('b2', 32), pg_temp.u(2), 'production');
create function pg_temp.reserved(n integer) returns uuid language sql as $$
  select (pg_temp.reserve(n)->'job'->>'id')::uuid
$$;
create temporary table jobs (name text primary key, id uuid) on commit drop;

insert into jobs values ('up', pg_temp.reserved(1));
select throws_ok($$ select public.ai_song_mark_uploaded(pg_temp.u(2), (select id from jobs where name = 'up'), true, 42.5) $$,
                 'P0001', 'NOT_FOUND', 'another account cannot submit the job');
select throws_ok($$ select public.ai_song_mark_uploaded(null, (select id from jobs where name = 'up'), true, 42.5) $$,
                 'P0001', 'NOT_FOUND', 'nor can nobody');
select throws_ok($$ select public.ai_song_mark_uploaded(pg_temp.u(1), gen_random_uuid(), true, 42.5) $$,
                 'P0001', 'NOT_FOUND', 'an unknown job is not found');
select is(public.ai_song_mark_uploaded(pg_temp.u(1), (select id from jobs where name = 'up'), true, 41.75) - 'job',
          '{"refusal": null}'::jsonb, 'a valid upload is accepted');
select is((select row(status, failure, uploaded_at = now(), next_check_at = now(), source_seconds, claimed_at is null)::text
             from public.ai_song_jobs where id = (select id from jobs where name = 'up')),
          '(queued,,t,t,41.75,t)', 'the job is queued, due at once, with the measured length');
select is(public.ai_song_mark_uploaded(pg_temp.u(1), (select id from jobs where name = 'up'), false, 1)->'job'->>'status',
          'queued', 'a second call changes nothing');
select public.ai_song_finish((select id from jobs where name = 'up'), pg_temp.claim((select id from jobs where name = 'up')), 'failed', 'rejected');

insert into jobs values ('invalid', pg_temp.reserved(1));
select is((public.ai_song_mark_uploaded(pg_temp.u(1), (select id from jobs where name = 'invalid'), false, 42.5)->'job') - '{id,created_at,finished_at}'::text[],
          '{"status": "failed", "failure": "source_invalid", "provider": "suno", "instrumental": true, "versions": [],
            "style": {"preset": "lofi", "label": "Lo-fi", "text": null},
            "source": {"kind": "draft", "id": "5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10", "seconds": 42.5}}'::jsonb,
          'an invalid file fails the job as source_invalid, without an error answer');
insert into jobs values ('short', pg_temp.reserved(1));
select is(public.ai_song_mark_uploaded(pg_temp.u(1), (select id from jobs where name = 'short'), true, 5.5)->'job'->>'failure',
          'source_invalid', 'a file whose real length is under the minimum is invalid');
insert into jobs values ('long', pg_temp.reserved(1));
select is(public.ai_song_mark_uploaded(pg_temp.u(1), (select id from jobs where name = 'long'), true, 61.5)->'job'->>'failure',
          'source_invalid', 'and so is one over the maximum');
insert into jobs values ('unmeasured', pg_temp.reserved(1));
select is(public.ai_song_mark_uploaded(pg_temp.u(1), (select id from jobs where name = 'unmeasured'), true, null)->'job'->>'failure',
          'source_invalid', 'or one whose length could not be measured');

insert into jobs values ('expired', pg_temp.reserved(1));
update public.ai_song_jobs set created_at = now() - interval '31 minutes' where id = (select id from jobs where name = 'expired');
select is(public.ai_song_mark_uploaded(pg_temp.u(1), (select id from jobs where name = 'expired'), true, 42.5) #>> '{job,failure}',
          'upload_expired', 'a reservation older than 30 minutes has expired');

insert into jobs values ('off', pg_temp.reserved(1));
update public.ai_song_settings set enabled = false;
select is(public.ai_song_mark_uploaded(pg_temp.u(1), (select id from jobs where name = 'off'), true, 42.5) #>> '{refusal}',
          'AI_SONG_UNAVAILABLE', 'switching off in between refuses the upload');
select is((select failure from public.ai_song_jobs where id = (select id from jobs where name = 'off')), 'unavailable',
          'and fails the job as unavailable');
select pg_temp.open_settings();
insert into jobs values ('paused', pg_temp.reserved(1));
update public.ai_song_settings set paused_reason = 'no_credit', paused_at = now();
select is(public.ai_song_mark_uploaded(pg_temp.u(1), (select id from jobs where name = 'paused'), true, 42.5) #>> '{refusal}',
          'AI_SONG_UNAVAILABLE', 'a pause in between does the same');
select pg_temp.open_settings();
insert into jobs values ('provider', pg_temp.reserved(1));
update public.ai_song_settings set provider = 'fake', tester_ids = array[pg_temp.u(1)];
select is(public.ai_song_mark_uploaded(pg_temp.u(1), (select id from jobs where name = 'provider'), true, 42.5) #>> '{refusal}',
          'AI_SONG_UNAVAILABLE', 'a job reserved for one provider is never sent to another');
select pg_temp.open_settings();

insert into jobs values ('withdrawn', pg_temp.reserved(1));
select pg_temp.sign_in(1);
select public.ai_song_withdraw_consent();
select is(public.ai_song_mark_uploaded(pg_temp.u(1), (select id from jobs where name = 'withdrawn'), true, 42.5) #>> '{refusal}',
          'CONSENT_REQUIRED', 'withdrawing permission in between refuses the upload');
select is((select failure from public.ai_song_jobs where id = (select id from jobs where name = 'withdrawn')), 'canceled',
          'and cancels the job');
select pg_temp.consent(1);
insert into jobs values ('reversioned', pg_temp.reserved(1));
update public.ai_song_settings set consent_version = 2;
select is(public.ai_song_mark_uploaded(pg_temp.u(1), (select id from jobs where name = 'reversioned'), true, 42.5) #>> '{refusal}',
          'CONSENT_REQUIRED', 'a new disclosure version in between does the same');
update public.ai_song_settings set consent_version = 1;
select is((select count(*) from public.notifications where kind like 'ai_song_%' and recipient_id = pg_temp.u(1)), 1::bigint,
          'only the job that had been queued sent a push; uploads that never started sent none');
delete from public.notifications where kind like 'ai_song_%';
delete from public.ai_song_jobs;
delete from jobs;

-- ============================================================ 13. the gate before audio leaves
create temporary table claims (name text primary key, job uuid, claim timestamptz) on commit drop;
create function pg_temp.at_gate(label text, n integer) returns void language plpgsql as $$
declare job uuid := pg_temp.queued(n);
begin
  insert into claims values (label, job, pg_temp.claim(job));
end
$$;
create function pg_temp.gate(label text) returns text language sql as $$
  select public.ai_song_begin_submission(c.job, c.claim) from claims c where c.name = label
$$;
create function pg_temp.gate_job(label text) returns text language sql as $$
  select row(j.status, j.failure, j.submit_started_at is null, j.submit_attempts)::text
    from public.ai_song_jobs j join claims c on c.job = j.id where c.name = label
$$;

select pg_temp.at_gate('go', 1);
select is(public.ai_song_begin_submission((select job from claims where name = 'go'), now()), 'stop',
          'the gate stops a worker whose claim is not the job''s');
select is(pg_temp.gate('go'), 'go', 'the gate opens once');
select is(pg_temp.gate_job('go'), '(queued,,f,1)', 'and stamps the attempt before the provider is called');
select is(pg_temp.gate('go'), 'stop', 'a second pass is stopped: the stamped attempt is never repeated blindly');
select is(pg_temp.gate_job('go'), '(queued,,f,1)', 'and changes nothing');
select is(public.ai_song_begin_submission(gen_random_uuid(), now()), 'stop', 'an unknown job is stopped');

select pg_temp.at_gate('off', 2);
update public.ai_song_settings set enabled = false;
select is(pg_temp.gate('off'), 'unavailable', 'switched off before sending: nothing leaves');
select is(pg_temp.gate_job('off'), '(failed,unavailable,t,0)', 'the job fails as unavailable with no attempt stamped');
select pg_temp.open_settings();

select pg_temp.at_gate('paused', 2);
update public.ai_song_settings set paused_reason = 'breaker', paused_at = now();
select is(pg_temp.gate('paused'), 'unavailable', 'paused before sending: nothing leaves');
select is(pg_temp.gate_job('paused'), '(failed,unavailable,t,0)', 'and no attempt is stamped');
select pg_temp.open_settings();

select pg_temp.at_gate('provider', 2);
update public.ai_song_settings set provider = 'fake', tester_ids = array[pg_temp.u(2)];
select is(pg_temp.gate('provider'), 'unavailable', 'provider changed before sending: nothing leaves');
select is(pg_temp.gate_job('provider'), '(failed,unavailable,t,0)', 'and no attempt is stamped');
select pg_temp.open_settings();

select pg_temp.at_gate('banned', 2);
insert into moderation_internal.bans (user_id) values (pg_temp.u(2));
select is(pg_temp.gate('banned'), 'unavailable', 'account banned before sending: nothing leaves');
select is(pg_temp.gate_job('banned'), '(failed,unavailable,t,0)', 'and no attempt is stamped');
delete from moderation_internal.bans where user_id = pg_temp.u(2);

select pg_temp.at_gate('withdrawn', 2);
select pg_temp.sign_in(2);
select public.ai_song_withdraw_consent();
select is(pg_temp.gate('withdrawn'), 'canceled', 'permission withdrawn before sending: nothing leaves');
select is(pg_temp.gate_job('withdrawn'), '(failed,canceled,t,0)', 'the job is canceled with no attempt stamped');
select pg_temp.consent(2);
select is((select count(*) from public.notifications where kind = 'ai_song_failed' and recipient_id = pg_temp.u(2)), 5::bigint,
          'each of the five jobs stopped at the gate tells its player once');
delete from public.notifications where kind like 'ai_song_%';
delete from public.ai_song_jobs;
delete from claims;

-- ============================================================ 14. the worker functions
insert into claims select 'w', q, null from pg_temp.queued(1) q;
select is((select count(*) from public.ai_song_claim((select job from claims where name = 'w'))), 1::bigint,
          'a due job can be claimed');
select is((select count(*) from public.ai_song_claim((select job from claims where name = 'w'))), 0::bigint,
          'but not twice: a claim is exclusive');
select is((select count(*) from public.ai_song_claim(null, 20)), 0::bigint, 'nor through the queue');
update public.ai_song_jobs set claimed_at = now() - interval '2 minutes 59 seconds';
select is((select count(*) from public.ai_song_claim(null, 20)), 0::bigint, 'a claim is live for three minutes');
update public.ai_song_jobs set claimed_at = now() - interval '3 minutes 1 second';
update claims set claim = pg_temp.claim(job) where name = 'w';
select isnt((select claim from claims where name = 'w'), null, 'a stale claim can be taken over');
select is((select checks from public.ai_song_jobs), 2, 'every successful claim is counted');
select is((select claimed_at from public.ai_song_jobs), (select claim from claims where name = 'w'),
          'the claim token round-trips as text with its microseconds');

-- Writes with an old claim change nothing.
create function pg_temp.w() returns uuid language sql as $$ select job from claims where name = 'w' $$;
create function pg_temp.wc() returns timestamptz language sql as $$ select claim from claims where name = 'w' $$;
select is(public.ai_song_release(pg_temp.w(), pg_temp.wc() - interval '1 microsecond', 30), false, 'release with an old claim is refused');
select is(public.ai_song_record_submission(pg_temp.w(), pg_temp.wc() - interval '1 microsecond', 'p-1', 10), false,
          'record_submission with an old claim is refused');
select is(public.ai_song_finish(pg_temp.w(), pg_temp.wc() - interval '1 microsecond', 'failed', 'provider_error'), false,
          'finish with an old claim is refused');
select is(public.ai_song_reserve_result(pg_temp.w(), pg_temp.wc() - interval '1 microsecond', 'a'), null,
          'reserve_result with an old claim allots nothing');
select is((select row(status, claimed_at = pg_temp.wc(), provider_job_id is null)::text from public.ai_song_jobs),
          '(queued,t,t)', 'and the job is untouched');

-- The outcomes of a release.
select is(public.ai_song_begin_submission(pg_temp.w(), pg_temp.wc()), 'go', 'through the gate');
select is(public.ai_song_release(pg_temp.w(), pg_temp.wc(), 30, 'not_accepted'), true, 'released: the provider started nothing');
select is((select row(submit_started_at is null, submit_attempts, claimed_at is null, next_check_at = now() + interval '30 seconds')::text
             from public.ai_song_jobs), '(t,1,t,t)', 'the stamp is cleared, the attempt stays counted, the next check is set');
select is((select count(*) from public.ai_song_claim(pg_temp.w())), 0::bigint, 'a released job is not due before its delay');
update public.ai_song_jobs set next_check_at = now();
update claims set claim = pg_temp.claim(job) where name = 'w';
select is(public.ai_song_begin_submission(pg_temp.w(), pg_temp.wc()), 'go', 'a job the provider did not accept may be sent again');
select throws_ok($$ select public.ai_song_release(pg_temp.w(), pg_temp.wc(), 1, 'continue', jsonb_build_object('blob', repeat('x', 2100))) $$,
                 'P0001', 'BAD_REQUEST', 'a "continue" state over 2 048 bytes is refused with a clear error');
select is((select row(submit_started_at is not null, submit_attempts, claimed_at = pg_temp.wc(), provider_state is null)::text
             from public.ai_song_jobs), '(t,2,t,t)', 'and changes nothing: the stamp and the claim stay');
select is(public.ai_song_release(pg_temp.w(), pg_temp.wc(), 1, 'continue', '{"step": 1}'), true, 'released: a preparatory step is done');
select is((select row(submit_started_at is null, submit_attempts, provider_state)::text from public.ai_song_jobs),
          '(t,1,"{""step"": 1}")', 'the stamp is cleared, the attempt is taken back and the state is kept');
update public.ai_song_jobs set next_check_at = now();
create temporary table claimed on commit drop as select c from public.ai_song_claim(pg_temp.w()) c;
update claims set claim = (select (c->>'claim')::timestamptz from claimed) where name = 'w';
select is((select c->'provider_state' from claimed), '{"step": 1}'::jsonb, 'the next claim hands the kept state back');
select is((select c - '{claim,checks,provider_state,id,user_id}'::text[] from claimed),
          '{"status": "queued", "provider": "suno", "provider_job_id": null, "instrumental": true,
            "style_prompt": "lo-fi hip hop, mellow, warm tape, dusty drums, relaxed",
            "source": {"format": "wav", "content_type": "audio/wav", "bytes": 7497644, "seconds": 42.5},
            "submit_started": false, "submit_age_seconds": null, "submit_attempts": 1, "copy_failures": 0,
            "results": []}'::jsonb,
          'a claim of a queued job says what to send and that nothing was sent yet');
select matches((select c->>'claim' from claimed), '^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{6}Z$',
               'the claim token is a UTC timestamp with microseconds');
select is(public.ai_song_begin_submission(pg_temp.w(), pg_temp.wc()), 'go', 'through the gate again');
select is(public.ai_song_release(pg_temp.w(), pg_temp.wc(), 20, 'unknown'), true, 'released: the outcome is unknown');
select is((select row(submit_started_at is not null, submit_attempts)::text from public.ai_song_jobs), '(t,2)',
          'the stamp stays');
update public.ai_song_jobs set next_check_at = now();
update claims set claim = pg_temp.claim(job) where name = 'w';
select is(public.ai_song_begin_submission(pg_temp.w(), pg_temp.wc()), 'stop', 'so the gate never opens for that job again');
select throws_ok($$ select public.ai_song_release(pg_temp.w(), pg_temp.wc(), 5, 'retry') $$, 'P0001', 'BAD_REQUEST',
                 'an unknown outcome is refused');
select is((select row(status, claimed_at = pg_temp.wc())::text from public.ai_song_jobs), '(queued,t)',
          'and leaves the job claimed');

-- Accepted by the provider.
select throws_ok($$ select public.ai_song_record_submission(pg_temp.w(), pg_temp.wc(), '', 10) $$, 'P0001', 'BAD_REQUEST',
                 'a provider job id is required');
select is(public.ai_song_record_submission(pg_temp.w(), pg_temp.wc(), 'p-1', 10), true, 'the provider''s job id is recorded');
select is((select row(status, provider_job_id, provider_state is null, claimed_at is null, next_check_at = now() + interval '10 seconds')::text
             from public.ai_song_jobs), '(generating,p-1,t,t,t)', 'the job is generating and due in ten seconds');
update public.ai_song_jobs set next_check_at = now();
update claims set claim = pg_temp.claim(job) where name = 'w';
select is((select row(status, claimed_at = pg_temp.wc())::text from public.ai_song_jobs), '(generating,t)',
          'the generating job is claimed for a poll');
select is(public.ai_song_release(pg_temp.w(), pg_temp.wc(), 5, 'not_accepted'), false,
          'once the provider has the job, "nothing started" is refused');
select is(public.ai_song_release(pg_temp.w(), pg_temp.wc(), 5, 'continue', '{}'), false, 'and so is "continue"');
select is((select submit_started_at is not null from public.ai_song_jobs), true, 'the stamp stays');
select is(public.ai_song_release(pg_temp.w(), pg_temp.wc(), 15, 'copy_failed'), true, 'released: a copy failed');
select is((select copy_failures from public.ai_song_jobs), 1, 'copy failures are counted');
update public.ai_song_jobs set next_check_at = now();

-- The claim's shape.
select is(pg_temp.keys((select c from public.ai_song_claim(pg_temp.w()) c)),
          'checks,claim,copy_failures,id,instrumental,provider,provider_job_id,provider_state,results,source,status,style_prompt,submit_age_seconds,submit_attempts,submit_started,user_id',
          'a claim carries what the worker needs');
update public.ai_song_jobs set claimed_at = null;
update claims set claim = pg_temp.claim(job) where name = 'w';

-- Results.
select throws_ok($$ select public.ai_song_finish(pg_temp.w(), pg_temp.wc(), 'ready') $$, 'P0001', 'NO_STORED_RESULT',
                 'a job cannot become ready without a stored version');
select throws_ok($$ select public.ai_song_finish(pg_temp.w(), pg_temp.wc(), 'ready', 'timeout') $$, 'P0001', 'BAD_REQUEST',
                 'ready takes no failure');
select throws_ok($$ select public.ai_song_finish(pg_temp.w(), pg_temp.wc(), 'failed') $$, 'P0001', 'BAD_REQUEST',
                 'failed needs one');
select is(public.ai_song_reserve_result(pg_temp.w(), pg_temp.wc(), 'res-b'), 1, 'the first result gets version 1');
select is(public.ai_song_reserve_result(pg_temp.w(), pg_temp.wc(), 'res-a'), 2, 'the next gets the lowest free number');
select is(public.ai_song_reserve_result(pg_temp.w(), pg_temp.wc(), 'res-b'), 1, 'the same result id always gets the same number');
select is(public.ai_song_record_result(pg_temp.w(), pg_temp.wc() - interval '1 microsecond', 2, 'audio/mpeg', 3009912, 127.9), true,
          'while the job is still being made, another worker''s object is left alone');
select is((select stored_at is null from public.ai_song_results where n = 2), true, 'but an old claim records nothing');
select is(public.ai_song_record_result(pg_temp.w(), pg_temp.wc(), 2, 'audio/mpeg', 3009912, 127.9), true, 'a version is recorded');
select is(public.ai_song_record_result(pg_temp.w(), pg_temp.wc(), 2, 'audio/wav', 1, 1), true, 'recording it again');
select is((select row(content_type, bytes, seconds, stored_at is not null)::text from public.ai_song_results where n = 2),
          '(audio/mpeg,3009912,127.9,t)', 'does not change what is stored');
select throws_ok($$ select public.ai_song_record_result(pg_temp.w(), pg_temp.wc(), 1, 'text/html', 10, 1) $$, '23514', null,
                 'only audio types can be recorded');
select is(public.ai_song_reserve_result(pg_temp.w(), pg_temp.wc(), 'res-c'), 3, 'a third result');
select is(public.ai_song_reserve_result(pg_temp.w(), pg_temp.wc(), 'res-d'), 4, 'and a fourth');
select is(public.ai_song_reserve_result(pg_temp.w(), pg_temp.wc(), 'res-e'), null, 'a fifth gets no number');
update public.ai_song_jobs set claimed_at = null;
create temporary table claimed_again on commit drop as select c from public.ai_song_claim(pg_temp.w()) c;
update claims set claim = (select (c->>'claim')::timestamptz from claimed_again) where name = 'w';
select is((select c->'results' from claimed_again),
          '[{"n": 1, "id": "res-b", "stored": false}, {"n": 2, "id": "res-a", "stored": true},
            {"n": 3, "id": "res-c", "stored": false}, {"n": 4, "id": "res-d", "stored": false}]'::jsonb,
          'a claim lists the versions allotted so far and which of them are stored');
select is((select row(c->>'status', c->>'provider_job_id', c->>'submit_started', c->>'copy_failures')::text from claimed_again),
          '(generating,p-1,true,1)', 'and the provider''s job id for the poll');
select is((select count(*) from public.ai_song_claim(null, 20)), 0::bigint, 'a held job is not handed out');
select is(public.ai_song_finish(pg_temp.w(), pg_temp.wc(), 'ready'), true, 'with a stored version the job becomes ready');
select is(public.ai_song_finish(pg_temp.w(), pg_temp.wc(), 'ready'), false, 'finishing twice does nothing');
select is(public.ai_song_finish(pg_temp.w(), pg_temp.wc(), 'failed', 'provider_error'), false, 'and nothing leaves ready');
select is((select row(status, failure, finished_at = date_trunc('milliseconds', now()), claimed_at is null, next_check_at is null)::text
             from public.ai_song_jobs), '(ready,,t,t,t)', 'the finished job holds no claim and no next check');
select is(public.ai_song_record_result(pg_temp.w(), pg_temp.wc(), 1, 'audio/mpeg', 3145728, 131.2), false,
          'a version that arrives after the job finished is refused, so the worker deletes its object');
select is(public.ai_song_record_result(pg_temp.w(), pg_temp.wc(), 2, 'audio/mpeg', 3009912, 127.9), true,
          'but an object that is a stored version is never deleted');
select is(jsonb_array_length(public.ai_song_get(pg_temp.u(1), pg_temp.w())->'job'->'versions'), 1,
          'only stored versions are shown');
select public.ai_song_delete(pg_temp.u(1), pg_temp.w());
select is(public.ai_song_record_result(pg_temp.w(), pg_temp.wc(), 2, 'audio/mpeg', 3009912, 127.9), false,
          'after the AI song is deleted every late object is refused');
select is(public.ai_song_record_result(gen_random_uuid(), now(), 1, 'audio/mpeg', 10, 1), false, 'as is one for an unknown job');
delete from public.ai_song_jobs;
delete from claims;

-- "Nothing started" clears the stamp, but only while the provider never accepted the job.
select pg_temp.at_gate('nothing', 1);
select pg_temp.gate('nothing');
select is(public.ai_song_finish((select job from claims where name = 'nothing'), (select claim from claims where name = 'nothing'),
                                'failed', 'provider_error', true), true, 'a job fails with nothing started');
select is(pg_temp.gate_job('nothing'), '(failed,provider_error,t,1)', 'its stamp is cleared, so it counts for nothing');
select is(ai_song_internal.day_count(), 0::bigint, 'not even for the day');
insert into claims select 'started', g, null from pg_temp.generating(2) g;
update claims set claim = pg_temp.claim(job) where name = 'started';
select is(public.ai_song_finish((select job from claims where name = 'started'), (select claim from claims where name = 'started'),
                                'failed', 'provider_error', true), true, 'a job the provider accepted fails');
select is(pg_temp.gate_job('started'), '(failed,provider_error,f,1)', 'and keeps its stamp whatever the worker claims');
select is(ai_song_internal.day_count(), 1::bigint, 'so it keeps its place in the day');

-- Several due jobs: oldest check first.
delete from public.ai_song_jobs;
delete from claims;
insert into claims select 'q1', q, null from pg_temp.queued(1) q;
insert into claims select 'q2', q, null from pg_temp.queued(2) q;
insert into claims select 'q3', q, null from pg_temp.queued(3) q;
update public.ai_song_jobs set next_check_at = now() - interval '5 seconds' where id = (select job from claims where name = 'q2');
update public.ai_song_jobs set next_check_at = now() + interval '5 seconds' where id = (select job from claims where name = 'q3');
select is((select c->>'id' from public.ai_song_claim() c), (select job::text from claims where name = 'q2'),
          'the queue hands out the job whose check is oldest');
select is((select c->>'id' from public.ai_song_claim() c), (select job::text from claims where name = 'q1'), 'then the next');
select is((select count(*) from public.ai_song_claim()), 0::bigint, 'and nothing that is not due yet');

-- Pausing.
select throws_ok($$ select public.ai_song_pause('') $$, 'P0001', 'BAD_REQUEST', 'a pause needs a reason');
select public.ai_song_pause('no_credit');
select is((select row(paused_reason, paused_at = now())::text from public.ai_song_settings), '(no_credit,t)', 'the worker can pause the public path');
select public.ai_song_pause('other');
select is((select paused_reason from public.ai_song_settings), 'no_credit', 'an existing pause is not overwritten');
select pg_temp.open_settings();
delete from public.notifications where kind like 'ai_song_%';
delete from public.ai_song_jobs;
delete from claims;

-- ============================================================ 15. pushes
-- Accounts 1 and 2 have a device; account 3 has none.
insert into jobs values ('ready', pg_temp.ready(1));
select is((select row(kind, dedupe_key = 'ai_song:' || (select id from jobs where name = 'ready'), status, actor_id is null, video_id is null)::text
             from public.notifications where recipient_id = pg_temp.u(1)),
          '(ai_song_ready,t,pending,t,t)', 'a finished AI song queues one "ready" push');
select ai_song_internal.finish((select id from jobs where name = 'ready'), 'ready', null);
select is((select count(*) from public.notifications where kind like 'ai_song_%'), 1::bigint, 'a second finish queues nothing');
insert into jobs values ('failed', pg_temp.generating(2));
select public.ai_song_finish((select id from jobs where name = 'failed'), pg_temp.claim((select id from jobs where name = 'failed')), 'failed', 'provider_error');
select is((select kind from public.notifications where recipient_id = pg_temp.u(2)), 'ai_song_failed',
          'a failure after queueing queues one "didn''t work" push');
insert into jobs values ('never', pg_temp.reserved(1));
select public.ai_song_delete(pg_temp.u(1), (select id from jobs where name = 'never'));
select is((select count(*) from public.notifications where kind like 'ai_song_%'), 2::bigint,
          'a job that was never queued sends nothing');
insert into jobs values ('nodevice', pg_temp.ready(3));
select is((select count(*) from public.notifications where recipient_id = pg_temp.u(3)), 0::bigint,
          'an account without a device gets none');
insert into jobs values ('quiet', pg_temp.queued(1));
select ai_song_internal.finish((select id from jobs where name = 'quiet'), 'failed', 'canceled', false);
select is((select count(*) from public.notifications where kind like 'ai_song_%'), 2::bigint,
          'a job closed quietly (account deletion) sends none');
select is((select array_agg(c.kind order by c.kind) from public.claim_push_notifications(100, 'production') c),
          array['ai_song_failed', 'ai_song_ready'], 'the dispatcher hands both kinds to send-push');
select throws_ok($$ insert into public.notifications (recipient_id, kind) values (pg_temp.u(1), 'ai_song_other') $$, '23514', null,
                 'other kinds are still refused');
delete from public.notifications where kind like 'ai_song_%';
delete from public.ai_song_jobs;
delete from jobs;

-- ============================================================ 16. time limits
insert into jobs values ('late-upload', pg_temp.reserved(1));
update public.ai_song_jobs set created_at = now() - interval '29 minutes' where id = (select id from jobs where name = 'late-upload');
select ai_song_internal.expire_stale(null);
select is((select status from public.ai_song_jobs where id = (select id from jobs where name = 'late-upload')), 'awaiting_upload',
          'a reservation is good for 30 minutes');
update public.ai_song_jobs set created_at = now() - interval '31 minutes' where id = (select id from jobs where name = 'late-upload');
select pg_temp.sign_in(1);
select pg_temp.status();
select is((select row(status, failure)::text from public.ai_song_jobs where id = (select id from jobs where name = 'late-upload')),
          '(failed,upload_expired)', 'then the caller''s next status check closes it');
insert into jobs values ('slow', pg_temp.generating(2));
insert into jobs values ('partial', pg_temp.generating(3));
insert into public.ai_song_results (job_id, n, provider_result_id, content_type, bytes, stored_at)
values ((select id from jobs where name = 'partial'), 1, 'a', 'audio/wav', 1000, now());
update public.ai_song_jobs set uploaded_at = now() - interval '19 minutes' where status = 'generating';
select ai_song_internal.expire_stale(null);
select is((select count(*) from public.ai_song_jobs where status = 'generating'), 2::bigint, 'a job has 20 minutes to be made');
update public.ai_song_jobs set uploaded_at = now() - interval '21 minutes' where status = 'generating';
select public.ai_song_sweep();
select is((select row(status, failure)::text from public.ai_song_jobs where id = (select id from jobs where name = 'slow')),
          '(failed,timeout)', 'after that a job with nothing stored fails as timeout');
select is((select row(status, failure)::text from public.ai_song_jobs where id = (select id from jobs where name = 'partial')),
          '(ready,)', 'and a job with a stored version becomes ready: a stored version wins');
select is((select kind from public.notifications where recipient_id = pg_temp.u(2)), 'ai_song_failed', 'the time-out is announced');
delete from public.notifications where kind like 'ai_song_%';
delete from public.ai_song_jobs;
delete from jobs;

-- ============================================================ 17. the breaker
update public.ai_song_settings set breaker_failures = 3;
-- finished_at orders the breaker's window; inside one transaction every finish shares a time, so age the earlier ones.
create function pg_temp.end_job(n integer, st text, fail text default null, provider_name text default 'suno',
                                was_sent boolean default true) returns boolean language plpgsql as $$
declare job uuid;
begin
  update public.ai_song_jobs set finished_at = finished_at - interval '1 minute' where finished_at is not null;
  job := pg_temp.seed(n, 'generating', sent => case when was_sent then now() end, provider_name => provider_name);
  if st = 'ready' then
    insert into public.ai_song_results (job_id, n, provider_result_id, content_type, bytes, stored_at)
    values (job, 1, 'a', 'audio/mpeg', 1000, now());
  end if;
  return ai_song_internal.finish(job, st, fail);
end
$$;
create function pg_temp.paused() returns text language sql as $$ select paused_reason from public.ai_song_settings $$;

select pg_temp.end_job(1, 'failed', 'provider_error');
select pg_temp.end_job(2, 'failed', 'timeout');
select is(pg_temp.paused(), null, 'two provider failures in a row do not pause');
select pg_temp.end_job(3, 'ready');
select pg_temp.end_job(4, 'failed', 'provider_error');
select pg_temp.end_job(5, 'failed', 'provider_error');
select is(pg_temp.paused(), null, 'a success in between restarts the count');
select pg_temp.end_job(6, 'failed', 'provider_error', provider_name => 'fake');
select pg_temp.end_job(7, 'failed', 'timeout', provider_name => 'fake');
select is(pg_temp.paused(), null, 'failures of the fake provider never count');
select pg_temp.end_job(8, 'failed', 'provider_error', was_sent => false);
select is(pg_temp.paused(), null, 'nor do jobs that were never sent');
select pg_temp.end_job(9, 'failed', 'rejected');
select pg_temp.end_job(10, 'failed', 'provider_error');
select pg_temp.end_job(11, 'failed', 'provider_error');
select is(pg_temp.paused(), null, 'a rejection is the provider working, so it restarts the count too');
select pg_temp.end_job(12, 'failed', 'timeout');
select is(pg_temp.paused(), 'breaker', 'three provider failures in a row pause the public path');
select is(pg_temp.avail(1), 'false', 'which closes the feature');
select is(pg_temp.refusal(1), 'AI_SONG_UNAVAILABLE', 'and refuses new reservations');
select public.ai_song_pause('no_credit');
select is(pg_temp.paused(), 'breaker', 'a later pause does not replace the breaker''s reason');
update public.ai_song_settings set paused_reason = null, paused_at = null;
select is(pg_temp.avail(1), 'true', 'clearing the pause reopens it');
update public.ai_song_settings set breaker_failures = 0;
select pg_temp.end_job(13, 'failed', 'provider_error');
select pg_temp.end_job(14, 'failed', 'provider_error');
select is(pg_temp.paused(), null, 'a breaker of 0 is disabled');
select pg_temp.open_settings();
delete from public.notifications where kind like 'ai_song_%';
delete from public.ai_song_jobs;

-- ============================================================ 18. reading: get and list
insert into jobs values ('song', pg_temp.ready(1));
create function pg_temp.song() returns uuid language sql as $$ select id from jobs where name = 'song' $$;
select is(pg_temp.keys(public.ai_song_get(pg_temp.u(1), pg_temp.song())), 'job,nudge,source', 'get answers the job and what the handler needs');
select is(pg_temp.keys(public.ai_song_get(pg_temp.u(1), pg_temp.song())->'job'),
          'created_at,failure,finished_at,id,instrumental,provider,source,status,style,versions',
          'a job object has exactly the ten keys of the contract');
select is(pg_temp.keys(public.ai_song_get(pg_temp.u(1), pg_temp.song())->'job'->'style'), 'label,preset,text', 'the style keys');
select is(pg_temp.keys(public.ai_song_get(pg_temp.u(1), pg_temp.song())->'job'->'source'), 'id,kind,seconds', 'the source keys');
select is(public.ai_song_get(pg_temp.u(1), pg_temp.song())->'job'->'versions',
          '[{"n": 1, "content_type": "audio/mpeg", "ext": "mp3", "bytes": 3145728, "seconds": 131.2, "reported": false,
             "url": null, "url_expires_at": null, "playback": {"kind": "audio", "embed_url": null}, "clip_id": null,
             "title": null, "style": null, "song_url": null, "cover_image_url": null}]'::jsonb,
          'a version has exactly its eight keys plus the six additive ones of 15.10, and no link from SQL');
select is(public.ai_song_get(pg_temp.u(1), pg_temp.song())->'source', '{"format": "wav", "bytes": 7497644}'::jsonb,
          'the declared source is for the handler only');
select matches(public.ai_song_get(pg_temp.u(1), pg_temp.song())->'job'->>'created_at', '^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z$',
               'job timestamps have the contract''s format');
select is(public.ai_song_get(pg_temp.u(1), pg_temp.song())->'job'->>'id', pg_temp.song()::text, 'ids are lowercase');
select throws_ok($$ select public.ai_song_get(pg_temp.u(2), pg_temp.song()) $$, 'P0001', 'NOT_FOUND',
                 'another account cannot read the job');
select throws_ok($$ select public.ai_song_get(null, pg_temp.song()) $$, 'P0001', 'NOT_FOUND', 'nor can nobody');
select throws_ok($$ select public.ai_song_get(pg_temp.u(1), gen_random_uuid()) $$, 'P0001', 'NOT_FOUND', 'an unknown job is not found');

-- Reports hide a version from its owner.
select throws_ok($$ select public.ai_song_report(pg_temp.u(2), pg_temp.song(), 1, 'offensive', null) $$, 'P0001', 'NOT_FOUND',
                 'another account cannot report the job');
select throws_ok($$ select public.ai_song_report(pg_temp.u(1), pg_temp.song(), 2, 'offensive', null) $$, 'P0001', 'NOT_FOUND',
                 'a version that does not exist cannot be reported');
select throws_ok($$ select public.ai_song_report(pg_temp.u(1), pg_temp.song(), 1, 'boring', null) $$, 'P0001', 'BAD_REQUEST',
                 'an unknown reason is refused');
select throws_ok($$ select public.ai_song_report(pg_temp.u(1), pg_temp.song(), 1, 'other', repeat('x', 301)) $$, 'P0001', 'BAD_REQUEST',
                 'a note is at most 300 characters');
select lives_ok($$ select public.ai_song_report(pg_temp.u(1), pg_temp.song(), 1, 'other', 'too quiet') $$, 'a player reports a version');
select is(public.ai_song_get(pg_temp.u(1), pg_temp.song()) #> '{job,versions,0,reported}', 'false'::jsonb,
          'a report for "something else" does not hide it');
select lives_ok($$ select public.ai_song_report(pg_temp.u(1), pg_temp.song(), 1, 'voice', null) $$, 'reporting again');
select is((select row(count(*), max(reason), max(status))::text from public.ai_song_reports), '(1,voice,open)',
          'replaces the first report');
select is(public.ai_song_get(pg_temp.u(1), pg_temp.song()) #> '{job,versions,0,reported}', 'true'::jsonb,
          'an open report with another reason hides the version');
update public.ai_song_reports set status = 'cleared', reviewed_at = now();
select is(public.ai_song_get(pg_temp.u(1), pg_temp.song()) #> '{job,versions,0,reported}', 'false'::jsonb,
          'a cleared report shows it again');
update public.ai_song_reports set status = 'removed';
select is(public.ai_song_get(pg_temp.u(1), pg_temp.song()) #> '{job,versions,0,reported}', 'false'::jsonb,
          'a removed report is no longer open either');
select public.ai_song_report(pg_temp.u(1), pg_temp.song(), 1, 'offensive', '  ');
select is((select row(status, reviewed_at is null, note is null)::text from public.ai_song_reports), '(open,t,t)',
          'reporting again opens the report again');
delete from public.ai_song_reports;

-- The nudge.
insert into jobs values ('making', pg_temp.queued(2));
select is(public.ai_song_get(pg_temp.u(2), (select id from jobs where name = 'making'))->'nudge', 'true'::jsonb,
          'a watched job whose check is due asks for a nudge');
select pg_temp.claim((select id from jobs where name = 'making'));
select is(public.ai_song_get(pg_temp.u(2), (select id from jobs where name = 'making'))->'nudge', 'false'::jsonb,
          'not while a worker holds it');
select is(public.ai_song_get(pg_temp.u(1), pg_temp.song())->'nudge', 'false'::jsonb, 'and never for a finished job');
select is(public.ai_song_get(pg_temp.u(2), (select id from jobs where name = 'making'))->'job'->'versions', '[]'::jsonb,
          'a job in the making shows no versions');

-- Serving switched off.
update public.ai_song_settings set library_enabled = false;
select throws_ok($$ select public.ai_song_get(pg_temp.u(1), pg_temp.song()) $$, 'P0001', 'NOT_FOUND',
                 'with serving disabled a ready job is not found');
select is(public.ai_song_get(pg_temp.u(1), pg_temp.song(), true)->'job'->>'status', 'ready',
          'but a repeated submit still answers the job as it is');
select is(public.ai_song_get(pg_temp.u(2), (select id from jobs where name = 'making'))->'job'->>'status', 'queued',
          'a job in the making can still be watched');
select is(public.ai_song_list(pg_temp.u(1), 20, null, null), '{"jobs": [], "next": null}'::jsonb, 'and every list is empty');
select pg_temp.sign_in(1);
select is(pg_temp.status()->'library', 'false'::jsonb, 'and the library is hidden');
update public.ai_song_settings set library_enabled = true;
select is(pg_temp.status()->'library', 'true'::jsonb, 'with serving enabled the account has a library');
update public.ai_song_settings set enabled = false;
select is(pg_temp.status() - '{consent,allowance,daily_resets_at,source,style,copy,contract,requires_plus,free_remaining,plus_active,active_job,daily_capacity,vocals,save,share,poll_seconds}'::text[],
          '{"available": false, "signed_in": true, "library": true}'::jsonb,
          'with the feature off, an account that made AI songs keeps its library');
select is(pg_temp.status(build => 0, platform => 'web')->'library', 'false'::jsonb, 'an unsupported build has no library');
select is(jsonb_array_length(public.ai_song_list(pg_temp.u(1), 20, null, null)->'jobs'), 1, 'and can still list them');
select pg_temp.open_settings();

-- Listing: newest first, only what was queued and is not deleted, pages over equal times.
delete from public.ai_song_jobs where id = (select id from jobs where name = 'making');
select pg_temp.seed(1, 'ready', sent => now());
select pg_temp.seed(1, 'failed', 'rejected', sent => now());
select pg_temp.seed(1, 'queued');
select pg_temp.seed(1, 'failed', 'canceled', uploaded => null);
select pg_temp.seed(1, 'awaiting_upload', uploaded => null);
select pg_temp.seed(2, 'ready', sent => now());
update public.ai_song_jobs set deleted_at = now() where id = (select pg_temp.seed(1, 'ready', sent => now()));
update public.ai_song_jobs set created_at = date_trunc('milliseconds', now()) where user_id = pg_temp.u(1);
create temporary table pages (n integer primary key, page jsonb) on commit drop;
insert into pages values (1, public.ai_song_list(pg_temp.u(1), 2, null, null));
insert into pages select 2, public.ai_song_list(pg_temp.u(1), 2, split_part(page->>'next', '|', 1)::timestamptz,
                                                split_part(page->>'next', '|', 2)::uuid) from pages where n = 1;
insert into pages select 3, public.ai_song_list(pg_temp.u(1), 2, split_part(page->>'next', '|', 1)::timestamptz,
                                                split_part(page->>'next', '|', 2)::uuid) from pages where n = 2;
select is((select array_agg(jsonb_array_length(page->'jobs') order by n) from pages), array[2, 2, 1],
          'five listed AI songs come as three pages of two');
select is((select array_agg(j->>'id' order by p.n, ord) from pages p, jsonb_array_elements(p.page->'jobs') with ordinality as t(j, ord)),
          (select array_agg(id::text order by id desc) from public.ai_song_jobs
            where user_id = pg_temp.u(1) and uploaded_at is not null and deleted_at is null),
          'no row is skipped or repeated when every row has the same creation time');
select matches((select page->>'next' from pages where n = 1), '^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z\|[0-9a-f-]{36}$',
               'the cursor has the documented shape');
select is((select page->'next' from pages where n = 3), 'null'::jsonb, 'the last page has no cursor');
select is(pg_temp.keys((select page from pages where n = 1)), 'jobs,next', 'a page has exactly two keys');
select is(jsonb_array_length(public.ai_song_list(pg_temp.u(1), 0, null, null)->'jobs'), 1, 'the limit is at least 1');
select is(jsonb_array_length(public.ai_song_list(pg_temp.u(1), 500, null, null)->'jobs'), 5, 'and at most 50');
select is(jsonb_array_length(public.ai_song_list(pg_temp.u(1), null, null, null)->'jobs'), 5, 'and 20 by default');
select is(public.ai_song_list(pg_temp.u(3), 20, null, null), '{"jobs": [], "next": null}'::jsonb, 'an account with none gets an empty list');
select is(public.ai_song_list(null, 20, null, null), '{"jobs": [], "next": null}'::jsonb, 'and so does nobody');
select is((select count(*) from jsonb_array_elements(public.ai_song_list(pg_temp.u(2), 20, null, null)->'jobs')), 1::bigint,
          'each account lists only its own');
delete from public.ai_song_jobs;
delete from jobs;

-- ============================================================ 19. deleting and sweeping
insert into jobs values ('awaiting', pg_temp.reserved(1));
select is(public.ai_song_delete(pg_temp.u(1), (select id from jobs where name = 'awaiting')),
          jsonb_build_object('deleted', true, 'job', (select id from jobs where name = 'awaiting')), 'an upload can be abandoned');
select is((select row(status, failure, deleted_at is not null)::text from public.ai_song_jobs where id = (select id from jobs where name = 'awaiting')),
          '(failed,canceled,t)', 'which closes the reservation as canceled');
insert into jobs values ('queued', pg_temp.queued(1));
select throws_ok($$ select public.ai_song_delete(pg_temp.u(1), (select id from jobs where name = 'queued')) $$,
                 'P0001', 'STILL_IN_PROGRESS', 'a queued job cannot be deleted');
select pg_temp.claim((select id from jobs where name = 'queued'));
update public.ai_song_jobs set status = 'generating', submit_started_at = now() where id = (select id from jobs where name = 'queued');
select throws_ok($$ select public.ai_song_delete(pg_temp.u(1), (select id from jobs where name = 'queued')) $$,
                 'P0001', 'STILL_IN_PROGRESS', 'nor one that is being generated');
select ai_song_internal.finish((select id from jobs where name = 'queued'), 'failed', 'rejected');
select is(public.ai_song_delete(pg_temp.u(1), (select id from jobs where name = 'queued'))->'deleted', 'true'::jsonb,
          'a failed job can be removed');

select pg_temp.consent(4);
select pg_temp.sign_in(4);
insert into jobs values ('own', (pg_temp.reserve(4, preset => null, txt => 'dreamy synth pop')->'job'->>'id')::uuid);
select public.ai_song_mark_uploaded(pg_temp.u(4), (select id from jobs where name = 'own'), true, 42.5);
update public.ai_song_jobs set status = 'generating', submit_started_at = now() where id = (select id from jobs where name = 'own');
insert into public.ai_song_results (job_id, n, provider_result_id, content_type, bytes, stored_at)
values ((select id from jobs where name = 'own'), 1, 'a', 'audio/mpeg', 1000, now());
select ai_song_internal.finish((select id from jobs where name = 'own'), 'ready', null);
select is(public.ai_song_get(pg_temp.u(4), (select id from jobs where name = 'own'))->'job'->'style',
          '{"preset": null, "label": "Your own", "text": "dreamy synth pop"}'::jsonb, 'own style text is shown to its player');
select is((select style_prompt from public.ai_song_jobs where id = (select id from jobs where name = 'own')), 'dreamy synth pop',
          'and is what the provider receives, with nothing added');
select throws_ok($$ select public.ai_song_delete(pg_temp.u(1), (select id from jobs where name = 'own')) $$,
                 'P0001', 'NOT_FOUND', 'another account cannot delete the AI song');
select throws_ok($$ select public.ai_song_delete(null, (select id from jobs where name = 'own')) $$,
                 'P0001', 'NOT_FOUND', 'nor can nobody');
select throws_ok($$ select public.ai_song_delete(pg_temp.u(4), gen_random_uuid()) $$, 'P0001', 'NOT_FOUND', 'an unknown job is not found');
select is(public.ai_song_delete(pg_temp.u(4), (select id from jobs where name = 'own'))->'deleted', 'true'::jsonb, 'its player can');
select is((select row(status, deleted_at = now(), style_text is null, style_prompt is null)::text from public.ai_song_jobs
            where id = (select id from jobs where name = 'own')), '(ready,t,t,t)', 'the row is marked and the style text erased');
update public.ai_song_jobs set deleted_at = now() - interval '1 hour' where id = (select id from jobs where name = 'own');
select is(public.ai_song_delete(pg_temp.u(4), (select id from jobs where name = 'own'))->'deleted', 'true'::jsonb, 'deleting twice answers the same');
select is((select deleted_at from public.ai_song_jobs where id = (select id from jobs where name = 'own')), now() - interval '1 hour',
          'and changes nothing');
select throws_ok($$ select public.ai_song_get(pg_temp.u(4), (select id from jobs where name = 'own')) $$, 'P0001', 'NOT_FOUND',
                 'a deleted AI song is no longer returned');
select is(public.ai_song_list(pg_temp.u(4), 20, null, null)->'jobs', '[]'::jsonb, 'or listed');
select is(pg_temp.status()->'library', 'false'::jsonb, 'and the account no longer has a library');
select is((pg_temp.status()->'allowance'->>'used')::int, 1, 'but it still used one of the month''s AI songs');

-- The sweep lists what to delete; a deletion is final only after the last upload link expired.
insert into jobs values ('kept', pg_temp.ready(2));
select is(public.ai_song_sweep()->'sources',
          jsonb_build_array(jsonb_build_object('job', (select id from jobs where name = 'kept'),
                                               'key', 'ai-songs/' || (select id from jobs where name = 'kept') || '/source.wav')),
          'the sweep lists the source of a finished AI song');
select is((select count(*) from jsonb_array_elements(public.ai_song_sweep()->'prefixes')), 3::bigint,
          'and the whole prefix of every failed or deleted job');
select is((select bool_and(p->>'prefix' = 'ai-songs/' || (p->>'job') || '/') from jsonb_array_elements(public.ai_song_sweep()->'prefixes') p),
          true, 'a prefix names the job and nothing else');
select public.ai_song_swept(array(select id from public.ai_song_jobs), 'source');
select public.ai_song_swept(array(select id from public.ai_song_jobs), 'all');
select is((select count(*) from public.ai_song_jobs where source_deleted_at is not null or objects_deleted_at is not null), 0::bigint,
          'while an upload link may still be valid nothing is recorded as gone');
select is((select count(*) from public.ai_song_results), 2::bigint, 'and no result row is dropped');
update public.ai_song_jobs set upload_url_expires_at = now() - interval '61 seconds';
select public.ai_song_swept(array(select id from public.ai_song_jobs), 'source');
select is((select row(source_deleted_at = now(), objects_deleted_at is null)::text from public.ai_song_jobs where id = (select id from jobs where name = 'kept')),
          '(t,t)', 'after the link expired the source is recorded as gone');
select is(public.ai_song_sweep()->'sources', '[]'::jsonb, 'and is no longer listed');
select public.ai_song_swept(array(select id from public.ai_song_jobs), 'all');
select is((select count(*) from public.ai_song_jobs where objects_deleted_at = now()), 3::bigint,
          'failed and deleted jobs are recorded as emptied');
select is((select objects_deleted_at from public.ai_song_jobs where id = (select id from jobs where name = 'kept')), null,
          'a kept AI song is never recorded as emptied');
select is((select array_agg(job_id) from public.ai_song_results), array[(select id from jobs where name = 'kept')],
          'the result rows of emptied jobs are dropped, the kept ones stay');
select is(public.ai_song_sweep(), '{"sources": [], "prefixes": []}'::jsonb, 'then there is nothing left to sweep');
select throws_ok($$ select public.ai_song_swept(array[gen_random_uuid()], 'everything') $$, 'P0001', 'BAD_REQUEST',
                 'the sweep records only what it knows');

-- Retention and forgetting.
update public.ai_song_jobs set finished_at = now() - interval '8 days' where id = (select id from jobs where name = 'kept');
select public.ai_song_sweep();
select is((select deleted_at from public.ai_song_jobs where id = (select id from jobs where name = 'kept')), null,
          'without a retention setting AI songs are kept');
update public.ai_song_settings set result_retention_days = 7;
select is(public.ai_song_sweep()->'prefixes',
          jsonb_build_array(jsonb_build_object('job', (select id from jobs where name = 'kept'),
                                               'prefix', 'ai-songs/' || (select id from jobs where name = 'kept') || '/')),
          'with one, an old AI song is removed like a player delete');
update public.ai_song_settings set result_retention_days = null;
update public.ai_song_jobs set deleted_at = now() - interval '91 days' where id = (select id from jobs where name = 'own');
update public.ai_song_jobs set deleted_at = now() - interval '91 days', objects_deleted_at = null where id = (select id from jobs where name = 'queued');
insert into public.ai_song_plus_checks (user_id, has_plus, checked_at) values
  (pg_temp.u(1), true, now() - interval '25 hours'), (pg_temp.u(1), false, now() - interval '23 hours');
-- Reservations that never got queued are never listed, so their player cannot delete them.
insert into jobs values ('unsent-old', pg_temp.seed(6, 'failed', 'upload_expired', uploaded => null)),
                        ('unsent-new', pg_temp.seed(6, 'failed', 'canceled', uploaded => null)),
                        ('sent-old', pg_temp.seed(6, 'failed', 'provider_error'));
update public.ai_song_jobs set objects_deleted_at = now() - interval '91 days'
 where id in (select id from jobs where name in ('unsent-old', 'sent-old'));
update public.ai_song_jobs set objects_deleted_at = now() - interval '89 days' where id = (select id from jobs where name = 'unsent-new');
select public.ai_song_sweep();
select is((select count(*) from public.ai_song_jobs where id = (select id from jobs where name = 'unsent-old')), 0::bigint,
          'a reservation that never got queued is forgotten 90 days after its objects went');
select is((select count(*) from public.ai_song_jobs where id = (select id from jobs where name = 'unsent-new')), 1::bigint,
          'not before');
select is((select count(*) from public.ai_song_jobs where id = (select id from jobs where name = 'sent-old')), 1::bigint,
          'and a failed AI song its player can see stays until its player deletes it');
select is((select count(*) from public.ai_song_jobs where id = (select id from jobs where name = 'own')), 0::bigint,
          'a row deleted more than 90 days ago, with its objects gone, is forgotten');
select is((select count(*) from public.ai_song_jobs where id = (select id from jobs where name = 'queued')), 1::bigint,
          'but never before its objects are recorded as gone');
select is((select count(*) from public.ai_song_plus_checks), 1::bigint, 'membership lookups are kept for a day');
delete from public.ai_song_plus_checks;
delete from public.notifications where kind like 'ai_song_%';
delete from public.ai_song_jobs;
delete from jobs;

-- ============================================================ 20. deleting the account
select pg_temp.consent(5);
insert into public.device_tokens (token, user_id, environment) values (repeat('e5', 32), pg_temp.u(5), 'production');
insert into jobs values ('gone-ready', pg_temp.ready(5));
insert into jobs values ('gone-sent', pg_temp.generating(5));
update public.ai_song_jobs set style_text = 'dreamy synth pop' where id = (select id from jobs where name = 'gone-ready');
select public.ai_song_report(pg_temp.u(5), (select id from jobs where name = 'gone-ready'), 1, 'other', null);
insert into public.ai_song_plus_checks (user_id, has_plus) values (pg_temp.u(5), true);
insert into jobs values ('stays', pg_temp.ready(1));
create temporary table before_delete on commit drop as select ai_song_internal.day_count() as day_count;
select is((select day_count from before_delete), 3::bigint, 'three jobs hold a place today');
delete from auth.users where id = pg_temp.u(5);
select is((select count(*) from public.profiles where id = pg_temp.u(5)), 0::bigint, 'the account is deleted');
select is((select count(*) from public.ai_song_jobs where id in (select id from jobs where name like 'gone-%')), 2::bigint,
          'its job rows remain');
select is((select bool_and(user_id is null and deleted_at is not null and style_text is null and style_prompt is null and source_id is null)
             from public.ai_song_jobs where id in (select id from jobs where name like 'gone-%')), true,
          'without the account, marked deleted, scrubbed of text and draft id');
select is((select row(status, failure, submit_started_at is not null)::text from public.ai_song_jobs where id = (select id from jobs where name = 'gone-sent')),
          '(failed,canceled,t)', 'a job in the making is closed, and stays counted as sent');
select is(ai_song_internal.day_count(), (select day_count from before_delete), 'the day''s count is unchanged');
select is((select count(*) from public.ai_song_consents where user_id = pg_temp.u(5)), 0::bigint, 'its agreements are gone');
select is((select count(*) from public.ai_song_reports where user_id = pg_temp.u(5)), 0::bigint, 'its reports are gone');
select is((select count(*) from public.ai_song_plus_checks where user_id = pg_temp.u(5)), 0::bigint, 'its membership lookups are gone');
select is((select count(*) from public.notifications where kind like 'ai_song_%' and recipient_id <> pg_temp.u(1)), 0::bigint,
          'and closing its jobs sent no push');
select is((select count(*) from jsonb_array_elements(public.ai_song_sweep()->'prefixes') p
            where (p->>'job')::uuid in (select id from jobs where name like 'gone-%')), 2::bigint,
          'the sweep then removes its files, whose keys need no account id');
select is((select row(user_id, deleted_at is null)::text from public.ai_song_jobs where id = (select id from jobs where name = 'stays')),
          '(' || pg_temp.u(1) || ',t)', 'other accounts'' AI songs are untouched');
delete from public.notifications where kind like 'ai_song_%';
delete from public.ai_song_jobs;
delete from jobs;

-- ============================================================ 21. HandStrudel+ lookups
select is(public.ai_song_plus_begin(pg_temp.u(1)), 'check', 'the first lookup goes to RevenueCat');
select is(public.ai_song_plus_begin(pg_temp.u(1)), 'check', 'a negative answer is not cached');
select public.ai_song_plus_confirm(pg_temp.u(1));
select is(public.ai_song_plus_begin(pg_temp.u(1)), 'cached', 'a positive answer is cached');
select is((select count(*) from public.ai_song_plus_checks where user_id = pg_temp.u(1)), 2::bigint, 'without another lookup');
select is(public.ai_song_plus_begin(pg_temp.u(2)), 'check', 'the cache is per account');
update public.ai_song_plus_checks set checked_at = now() - interval '11 minutes' where user_id = pg_temp.u(1);
select is(public.ai_song_plus_begin(pg_temp.u(1)), 'check', 'after ten minutes the membership is looked up again');
insert into public.ai_song_plus_checks (user_id, has_plus) select pg_temp.u(1), false from generate_series(1, 7);
select is(public.ai_song_plus_begin(pg_temp.u(1)), 'limited', 'ten lookups in an hour is the limit');
update public.ai_song_plus_checks set checked_at = now() - interval '61 minutes' where user_id = pg_temp.u(1);
select is(public.ai_song_plus_begin(pg_temp.u(1)), 'check', 'an hour later lookups are allowed again');
delete from public.ai_song_plus_checks;

-- ============================================================ 22. the scheduler
-- Own text of a reservation that never got queued is erased an hour after it ended, by its own
-- cron job, worker or not.
insert into jobs values ('unsent', pg_temp.seed(3, 'failed', 'canceled', uploaded => null)),
                        ('unsent-recent', pg_temp.seed(3, 'failed', 'source_invalid', uploaded => null)),
                        ('sent', pg_temp.seed(3, 'failed', 'provider_error'));
update public.ai_song_jobs set style_preset = null, style_label = 'Your own', style_text = 'dreamy synth pop',
       style_prompt = 'dreamy synth pop', finished_at = now() - interval '61 minutes'
 where id in (select id from jobs where name in ('unsent', 'sent'));
update public.ai_song_jobs set style_preset = null, style_label = 'Your own', style_text = 'dreamy synth pop',
       style_prompt = 'dreamy synth pop', finished_at = now() - interval '59 minutes'
 where id = (select id from jobs where name = 'unsent-recent');
select is((select command from cron.job where jobname = 'forget-ai-song-unsent-text' and schedule = '17 * * * *'),
          'select ai_song_internal.forget_unsent_text()', 'a cron job of its own erases unsent text every hour');
select lives_ok($$ select ai_song_internal.forget_unsent_text() $$, 'it needs no worker');
select is((select row(style_text is null, style_prompt is null, style_label)::text from public.ai_song_jobs
            where id = (select id from jobs where name = 'unsent')), '(t,t,"Your own")',
          'and erases the own text of a reservation that never got queued, an hour after it ended');
select is((select string_agg(name, ',' order by name) from jobs join public.ai_song_jobs j using (id) where j.style_text is not null),
          'sent,unsent-recent', 'but not sooner, and never that of an AI song its player can see and delete');
select lives_ok($$ select ai_song_internal.kick_worker() $$, 'with nothing due the scheduler runs without a worker configured');
select is(pg_temp.http_calls(), 0::bigint, 'without a call');
delete from public.ai_song_jobs;
delete from jobs;
insert into jobs values ('due-early', pg_temp.seed(2, 'queued'));
select throws_ok($$ select ai_song_internal.kick_worker() $$, 'P0001', null,
                 'with work waiting and no worker configured the cron run fails, so cron.job_run_details shows it');
select is(pg_temp.http_calls(), 0::bigint, 'and makes no call');
delete from public.ai_song_jobs;
delete from jobs;

select ok(pg_temp.store_worker_secrets(), 'the worker URL and secret are stored in Vault');
select ai_song_internal.kick_worker();
select is(pg_temp.http_calls(), 0::bigint, 'with nothing due the scheduler makes no call');
insert into jobs values ('done', pg_temp.ready(1));
select ai_song_internal.kick_worker();
select is(pg_temp.http_calls(), 0::bigint, 'none for a finished job whose upload link may still be valid');
update public.ai_song_jobs set upload_url_expires_at = now() - interval '61 seconds';
select ai_song_internal.kick_worker();
select is(pg_temp.http_calls(), 1::bigint, 'one once the link has expired, so the source is deleted for good');
select public.ai_song_swept(array(select id from public.ai_song_jobs), 'source');
select ai_song_internal.kick_worker();
select is(pg_temp.http_calls(), 1::bigint, 'none after that');
insert into jobs values ('due', pg_temp.queued(2));
select ai_song_internal.kick_worker();
select is(pg_temp.http_calls(), 2::bigint, 'one for a job whose check is due');
select is((select count(*) from ai_song_internal.worker_calls), 2::bigint,
          'every call is recorded, so its answer can be read back from net._http_response');
update public.ai_song_jobs set next_check_at = now() + interval '10 seconds' where id = (select id from jobs where name = 'due');
select ai_song_internal.kick_worker();
select is(pg_temp.http_calls(), 2::bigint, 'none while its next check lies ahead');
insert into jobs values ('stale', pg_temp.reserved(3));
update public.ai_song_jobs set created_at = now() - interval '31 minutes' where id = (select id from jobs where name = 'stale');
select ai_song_internal.kick_worker();
select is(pg_temp.http_calls(), 3::bigint, 'and one to close a reservation that expired');
select is((select count(*) from ai_song_internal.worker_calls), 3::bigint, 'recorded too');

-- ============================================================ 23. the notifications kind check
select is((select convalidated from pg_constraint
            where conname = 'notifications_kind_check' and conrelid = 'public.notifications'::regclass), true,
          'the kind check is added NOT VALID and validated by its own migration');

select * from finish();
rollback;
