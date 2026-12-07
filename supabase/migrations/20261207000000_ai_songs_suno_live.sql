-- AI songs, Suno live (docs/ai-songs.md 6.7, 6.8, 15.10): what the real Suno adapter needs.
--
--   * The owner's single Suno sign-in (OAuth, through Suno's MCP server): one service-role-only
--     row with the client id, the refresh and access tokens and their state. Refreshes are
--     serialized by a lease taken under the row lock, and a rotated refresh token is saved in the
--     same statement that saves the new access token. No function returns a token; the worker
--     reads the row with the service role, and nothing logs it.
--   * Suno results are not copied: a version is Suno clip metadata played through Suno's embed
--     player. `ai_song_results` gains the embed columns and `job_json` the additive keys of 4.5.
--   * Every Suno clip that may have been made public and is not (or no longer) shown is unpublished:
--     deleted and reported songs, every clip of a failed job, and clips a ready job ended without
--     (a publish still pending, a record that failed). A queue the worker drains, with retries.
--   * The Suno settings: the two playlists, the upload hosts, how the adapter signs in, and a
--     global day cap of 45.
--
-- Still ships switched off: `enabled` and `provider` are not touched, so nothing is available and
-- no job, call or cron HTTP request can start because of this migration.

-- ---------------------------------------------------------------- settings
alter table public.ai_song_settings
  alter column daily_global_cap set default 45,
  add column suno_songs_playlist_id text default 'be429198-eaf6-41ae-8859-6bf1e9a29986'
    check (suno_songs_playlist_id ~ '^[0-9A-Za-z-]{1,64}$'),
  add column suno_uploads_playlist_id text default '43040c9b-cbb1-4e83-acc1-f44bc812f518'
    check (suno_uploads_playlist_id ~ '^[0-9A-Za-z-]{1,64}$'),
  -- 'oauth': the owner's stored sign-in, whose breaking closes Suno (open_to). 'api_key': the
  -- SUNO_API_KEY function secret, which the adapter prefers anyway; a stale sign-in row then
  -- closes nothing. The owner sets this when switching (6.8).
  add column suno_auth text not null default 'oauth' check (suno_auth in ('oauth', 'api_key')),
  add column suno_upload_hosts text[] not null
    default '{suno-external-api-raw-prod.s3.us-east-2.amazonaws.com}'
    check (cardinality(suno_upload_hosts) <= 10
           and array_to_string(suno_upload_hosts, ' ') ~ '^([a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+( |$))*$');

-- Suno publishes at most 100 songs per account per UTC day and every AI song publishes two: 45
-- leaves a margin. Only a cap still at the old shipped default is raised.
update public.ai_song_settings set daily_global_cap = 45, updated_at = now() where daily_global_cap = 20;

-- ---------------------------------------------------------------- embed results
alter table public.ai_song_results
  drop constraint ai_song_results_check,
  drop constraint ai_song_results_check1,
  add column playback text not null default 'audio' check (playback in ('audio', 'embed')),
  add column title text check (char_length(title) between 1 and 256),
  add column style text check (char_length(style) between 1 and 1000),
  add column song_url text check (song_url ~ '^https://suno\.com/song/[0-9A-Za-z-]{1,64}$'),
  add column cover_image_url text
    check (char_length(cover_image_url) <= 400
           and cover_image_url ~ '^https://([a-z0-9-]+\.)*suno\.(ai|com)/[A-Za-z0-9._~/%-]+$'),
  -- An audio version is stored when its file is: type and size are known exactly then.
  add constraint ai_song_results_audio_stored check (
    playback <> 'audio' or ((stored_at is null) = (content_type is null) and (stored_at is null) = (bytes is null))),
  -- An embed version has no file; its result id is the provider's clip id.
  add constraint ai_song_results_embed_clip check (
    playback <> 'embed' or (content_type is null and bytes is null and provider_result_id ~ '^[0-9A-Za-z-]{1,64}$'));

-- The job object of 4.5 with the additive version keys of contract 1 (15.10): `playback`
-- ({kind, embed_url}), `clip_id`, `title`, `style`, `song_url`, `cover_image_url`. An audio version
-- keeps its file keys and has null for the Suno ones; an embed version is the reverse. A reported
-- version has no embed link, song link or clip id (from which the embed link could be rebuilt), as
-- it has no play link.
create or replace function ai_song_internal.job_json(j public.ai_song_jobs) returns jsonb
language sql stable set search_path = '' as $$
  select jsonb_build_object(
    'id', j.id,
    'status', j.status,
    'failure', j.failure,
    'provider', j.provider,
    'created_at', ai_song_internal.ts(j.created_at),
    'finished_at', ai_song_internal.ts(j.finished_at),
    'style', jsonb_build_object('preset', j.style_preset, 'label', j.style_label, 'text', j.style_text),
    'instrumental', j.instrumental,
    'source', jsonb_build_object('kind', j.source_kind, 'id', j.source_id, 'seconds', j.source_seconds),
    'versions', case when j.status = 'ready' then coalesce((
        select jsonb_agg(jsonb_build_object(
                 'n', r.n,
                 'content_type', r.content_type,
                 'ext', case r.content_type when 'audio/mpeg' then 'mp3' when 'audio/wav' then 'wav'
                                            when 'audio/mp4' then 'm4a' end,
                 'bytes', r.bytes,
                 'seconds', r.seconds,
                 'reported', x.reported,
                 'url', null,
                 'url_expires_at', null,
                 'playback', jsonb_build_object(
                   'kind', r.playback,
                   'embed_url', case when r.playback = 'embed' and not x.reported
                                     then 'https://suno.com/embed/' || r.provider_result_id end),
                 'clip_id', case when r.playback = 'embed' and not x.reported then r.provider_result_id end,
                 'title', r.title,
                 'style', r.style,
                 'song_url', case when not x.reported then r.song_url end,
                 'cover_image_url', r.cover_image_url) order by r.n)
          from public.ai_song_results r
         cross join lateral (
           select exists (select 1 from public.ai_song_reports p
                           where p.job_id = r.job_id and p.version_n = r.n
                             and p.status = 'open' and p.reason <> 'other') as reported) x
         where r.job_id = j.id and r.stored_at is not null), '[]'::jsonb)
      else '[]'::jsonb end)
$$;

-- The version number of one provider result, as in 5.5, now told how the result will be played.
-- An embed result is reserved as one (p_playback 'embed') before the worker asks the provider to
-- publish it, so from then on every way the job can end queues its unpublish, whether or not it
-- was ever recorded (Suno may publish a `publish_pending` clip on its own, later).
drop function public.ai_song_reserve_result(uuid, timestamptz, text);
create function public.ai_song_reserve_result(p_job uuid, p_claim timestamptz, p_provider_result_id text,
                                              p_playback text default 'audio')
returns integer
language plpgsql security definer set search_path = '' as $$
declare
  slot integer;
begin
  if p_provider_result_id is null or char_length(p_provider_result_id) not between 1 and 200
     or coalesce(p_playback, '') not in ('audio', 'embed')
     or (p_playback = 'embed' and p_provider_result_id !~ '^[0-9A-Za-z-]{1,64}$') then
    raise exception 'BAD_REQUEST' using errcode = 'P0001';
  end if;
  perform 1 from public.ai_song_jobs
    where id = p_job and status = 'generating' and claimed_at = p_claim
      for update;
  if not found then return null; end if;
  select r.n into slot from public.ai_song_results r
   where r.job_id = p_job and r.provider_result_id = p_provider_result_id;
  if found then
    if p_playback = 'embed' then
      update public.ai_song_results set playback = 'embed'
       where job_id = p_job and n = slot and stored_at is null and playback <> 'embed';
    end if;
    return slot;
  end if;
  select min(g.n) into slot from generate_series(1, 4) g(n)
   where not exists (select 1 from public.ai_song_results r where r.job_id = p_job and r.n = g.n);
  if slot is null then return null; end if;
  insert into public.ai_song_results (job_id, n, provider_result_id, playback)
  values (p_job, slot, p_provider_result_id, p_playback);
  return slot;
end
$$;

-- Records that version p_n is a published embed (the Suno clip, its metadata). The same rules as
-- ai_song_record_result: false means the job ended without it or was deleted meanwhile, and then
-- the clip, which was just made public, is queued to be unpublished in the same transaction.
-- Links that are not Suno's own song page or image host are dropped, never stored.
create function public.ai_song_record_embed_result(p_job uuid, p_claim timestamptz, p_n integer, p_seconds real,
                                                   p_title text, p_style text, p_song_url text,
                                                   p_cover_image_url text)
returns boolean
language plpgsql security definer set search_path = '' as $$
declare
  j public.ai_song_jobs;
  kept boolean;
begin
  select * into j from public.ai_song_jobs where id = p_job for update;
  if not found then return false; end if;
  if j.deleted_at is not null then
    perform ai_song_internal.enqueue_unpublish(p_job, p_n, 'deleted');
    return false;
  end if;
  if j.status = 'generating' and j.claimed_at = p_claim then
    update public.ai_song_results
       set playback = 'embed', content_type = null, bytes = null,
           seconds = case when p_seconds > 0 then p_seconds end,
           title = nullif(left(btrim(coalesce(p_title, '')), 256), ''),
           style = nullif(left(btrim(coalesce(p_style, '')), 1000), ''),
           song_url = case when p_song_url ~ '^https://suno\.com/song/[0-9A-Za-z-]{1,64}$' then p_song_url end,
           cover_image_url = case when char_length(p_cover_image_url) <= 400
                                       and p_cover_image_url ~ '^https://([a-z0-9-]+\.)*suno\.(ai|com)/[A-Za-z0-9._~/%-]+$'
                                  then p_cover_image_url end,
           stored_at = now()
     where job_id = p_job and n = p_n and stored_at is null
       and provider_result_id ~ '^[0-9A-Za-z-]{1,64}$';
  end if;
  kept := j.status = 'generating'
       or exists (select 1 from public.ai_song_results r
                   where r.job_id = p_job and r.n = p_n and r.stored_at is not null);
  if not kept then perform ai_song_internal.enqueue_unpublish(p_job, p_n, 'discarded'); end if;
  return kept;
end
$$;

-- ---------------------------------------------------------------- unpublish queue
-- A Suno clip is made private again and taken off the playlist when its song is deleted (by the
-- player, retention, the owner or with the account) or reported, when its job fails, and when a
-- ready job ended without it. Rows outlive the job (no foreign key), so the work is not lost when
-- the job's results are swept.
--   deleted    the job was deleted            reported   an open report hides the version
--   failed     the job ended failed           discarded  the job ended (or was ended) without it
create table public.ai_song_unpublish (
  provider text not null check (provider in ('fake', 'suno')),
  clip_id text not null check (clip_id ~ '^[0-9A-Za-z-]{1,64}$'),
  job_id uuid,
  reason text not null check (reason in ('deleted', 'reported', 'failed', 'discarded')),
  created_at timestamptz not null default now(),
  next_attempt_at timestamptz not null default now(),
  claimed_at timestamptz,
  attempts integer not null default 0,
  done_at timestamptz,
  last_error text check (char_length(last_error) <= 60),
  primary key (provider, clip_id)
);
create index ai_song_unpublish_due on public.ai_song_unpublish (next_attempt_at) where done_at is null;
create index ai_song_unpublish_job on public.ai_song_unpublish (job_id) where done_at is null;

-- Every embed result counts from its reservation on, recorded or not: it is reserved before the
-- worker asks the provider to publish it, and Suno may publish it later on its own
-- (`publish_pending`). Making a clip private is idempotent and never capped, so an extra one costs
-- nothing. p_unstored_only: only what a ready job ended without.
create function ai_song_internal.enqueue_unpublish(p_job uuid, p_n integer, p_reason text,
                                                   p_unstored_only boolean default false) returns void
language sql security definer set search_path = '' as $$
  insert into public.ai_song_unpublish as u (provider, clip_id, job_id, reason)
  select j.provider, r.provider_result_id, j.id, p_reason
    from public.ai_song_jobs j
    join public.ai_song_results r on r.job_id = j.id
   where j.id = p_job and r.playback = 'embed'
     and r.provider_result_id ~ '^[0-9A-Za-z-]{1,64}$'
     and (p_n is null or r.n = p_n)
     and not (coalesce(p_unstored_only, false) and r.stored_at is not null)
  on conflict (provider, clip_id) do update
    set reason = excluded.reason, job_id = excluded.job_id, next_attempt_at = now(), claimed_at = null,
        attempts = 0, done_at = null, last_error = null
$$;

create function ai_song_internal.unpublish_deleted() returns trigger
language plpgsql security definer set search_path = '' as $$
begin
  if new.deleted_at is not null and old.deleted_at is null then
    perform ai_song_internal.enqueue_unpublish(new.id, null, 'deleted');
  end if;
  return null;
end
$$;
create trigger ai_song_unpublish_deleted after update of deleted_at on public.ai_song_jobs
  for each row execute function ai_song_internal.unpublish_deleted();

-- A job that ends failed (an error, a time-out, a give-up after publishing) shows nothing: all its
-- clips. A job that ends ready shows its stored versions: the clips it ended without.
create function ai_song_internal.unpublish_ended() returns trigger
language plpgsql security definer set search_path = '' as $$
begin
  if new.status = 'failed' and old.status <> 'failed' then
    perform ai_song_internal.enqueue_unpublish(new.id, null, 'failed');
  elsif new.status = 'ready' and old.status <> 'ready' then
    perform ai_song_internal.enqueue_unpublish(new.id, null, 'discarded', true);
  end if;
  return null;
end
$$;
create trigger ai_song_unpublish_ended after update of status on public.ai_song_jobs
  for each row execute function ai_song_internal.unpublish_ended();

create function ai_song_internal.unpublish_reported() returns trigger
language plpgsql security definer set search_path = '' as $$
begin
  -- The same reports that hide a version (4.5 `reported`). An "other" report hides nothing, so it
  -- unpublishes nothing: the owner reviews it (15.6) and a removal deletes the song, which does.
  if new.status = 'open' and new.reason <> 'other' then
    perform ai_song_internal.enqueue_unpublish(new.job_id, new.version_n, 'reported');
  end if;
  return null;
end
$$;
create trigger ai_song_unpublish_reported after insert or update on public.ai_song_reports
  for each row execute function ai_song_internal.unpublish_reported();

-- Hands out due unpublish work (all of it, or one job's), each item leased for two minutes.
create function public.ai_song_unpublish_claim(p_job uuid default null, p_limit integer default 10)
returns jsonb
language plpgsql security definer set search_path = '' as $$
declare
  out jsonb;
begin
  delete from public.ai_song_unpublish where done_at < now() - interval '90 days';
  with due as (
    select u.provider, u.clip_id from public.ai_song_unpublish u
     where u.done_at is null and u.next_attempt_at <= now()
       and (u.claimed_at is null or u.claimed_at < now() - interval '2 minutes')
       and (p_job is null or u.job_id = p_job)
     order by u.next_attempt_at, u.clip_id
     limit greatest(1, least(coalesce(p_limit, 10), 50))
       for update skip locked
  ), claimed as (
    update public.ai_song_unpublish u set claimed_at = clock_timestamp()
      from due where u.provider = due.provider and u.clip_id = due.clip_id
    returning u.provider, u.clip_id, u.reason, u.next_attempt_at
  )
  select coalesce(jsonb_agg(jsonb_build_object('provider', c.provider, 'clip_id', c.clip_id, 'reason', c.reason)
                            order by c.next_attempt_at, c.clip_id), '[]'::jsonb)
    into out from claimed c;
  return out;
end
$$;

-- The outcome of one unpublish. A failure is retried with back-off (1 minute doubling, at most
-- 6 hours) and given up after 40 tries, keeping its error for the owner (15.4).
create function public.ai_song_unpublish_done(p_provider text, p_clip_id text, p_ok boolean, p_error text default null)
returns void
language sql security definer set search_path = '' as $$
  update public.ai_song_unpublish
     set claimed_at = null,
         attempts = attempts + case when coalesce(p_ok, false) then 0 else 1 end,
         done_at = case when coalesce(p_ok, false) or attempts + 1 >= 40 then now() end,
         last_error = case when coalesce(p_ok, false) then null else left(coalesce(p_error, 'failed'), 60) end,
         next_attempt_at = now() + least(interval '6 hours', interval '1 minute' * power(2, least(attempts, 20)))
   where provider = p_provider and clip_id = p_clip_id and done_at is null
$$;

-- The scheduler also wakes the worker for due unpublish work (otherwise unchanged from 5.8).
create or replace function ai_song_internal.kick_worker() returns void
language plpgsql security definer set search_path = '' as $$
declare
  url text;
  secret text;
  request bigint;
begin
  -- One EXISTS per kind of pending work, each served by its own partial index.
  if not (
       exists (select 1 from public.ai_song_jobs j
                where j.status in ('queued', 'generating') and j.next_check_at <= now())
    or exists (select 1 from public.ai_song_jobs j
                where j.status = 'awaiting_upload' and j.created_at < now() - interval '30 minutes')
    or exists (select 1 from public.ai_song_jobs j
                where j.status = 'ready' and j.deleted_at is null and j.source_deleted_at is null
                  and j.upload_url_expires_at < now() - interval '1 minute')
    or exists (select 1 from public.ai_song_jobs j
                where (j.status = 'failed' or j.deleted_at is not null) and j.objects_deleted_at is null
                  and j.upload_url_expires_at < now() - interval '1 minute')
    or exists (select 1 from public.ai_song_unpublish u
                where u.done_at is null and u.next_attempt_at <= now()
                  and (u.claimed_at is null or u.claimed_at < now() - interval '2 minutes'))) then
    return;
  end if;
  select decrypted_secret into url from vault.decrypted_secrets where name = 'ai_song_worker_url';
  select decrypted_secret into secret from vault.decrypted_secrets where name = 'ai_song_worker_secret';
  if url is null or secret is null then
    -- Work is waiting (possibly files of a deleted account) and nothing can do it: fail the cron
    -- run, so cron.job_run_details shows it (15.4).
    raise exception 'ai_song worker is not configured: Vault secrets ai_song_worker_url / ai_song_worker_secret are missing';
  end if;
  request := net.http_post(url := url, body := '{}'::jsonb,
                           headers := jsonb_build_object('Content-Type', 'application/json',
                                                         'x-ai-song-worker-secret', secret),
                           timeout_milliseconds := 55000);
  insert into ai_song_internal.worker_calls (request_id) values (request) on conflict do nothing;
  delete from ai_song_internal.worker_calls where called_at < now() - interval '1 day';
end
$$;

-- ---------------------------------------------------------------- the owner's Suno sign-in
-- One row, written by the owner's bootstrap CLI (tools/suno-signin.ts) through
-- ai_song_suno_store_credential, refreshed by the worker. Service role only.
create table public.ai_song_suno_credential (
  id boolean primary key default true check (id),
  client_id text not null check (char_length(client_id) between 1 and 300),
  refresh_token text check (char_length(refresh_token) between 1 and 8192),
  access_token text check (char_length(access_token) between 1 and 16384),
  access_expires_at timestamptz,
  granted_scope text check (char_length(granted_scope) <= 1000),
  -- 'broken': the sign-in no longer works (invalid_grant); the owner runs the sign-in again.
  status text not null default 'ok' check (status in ('ok', 'broken')),
  last_error text check (char_length(last_error) <= 60),
  last_error_at timestamptz,
  refresh_lease uuid,
  refresh_lease_until timestamptz,
  refreshed_at timestamptz,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

do $$
declare t text;
begin
  foreach t in array array['ai_song_unpublish', 'ai_song_suno_credential'] loop
    execute format('alter table public.%I enable row level security', t);
    execute format('revoke all on public.%I from public, anon, authenticated', t);
    execute format('grant all on public.%I to service_role', t);
  end loop;
end $$;

-- A broken sign-in closes the public Suno path, like a pause: nothing new is offered, and jobs not
-- yet sent fail as `unavailable` (uncharged) at the gate. Only while the adapter signs in with it
-- (`suno_auth = 'oauth'`). Otherwise unchanged from 5.4.
create or replace function ai_song_internal.open_to(s public.ai_song_settings, p_user uuid)
returns boolean language sql stable set search_path = '' as $$
  select coalesce(
    (s.provider <> 'suno' or s.suno_auth <> 'oauth'
     or not exists (select 1 from public.ai_song_suno_credential c where c.id and c.status = 'broken'))
    and case
      when p_user is null then s.enabled and s.provider = 'suno' and s.paused_reason is null
      else not public.account_is_banned(p_user)
           and ((s.enabled and s.provider = 'suno' and s.paused_reason is null)
                or (p_user = any (s.tester_ids) and s.provider in ('fake', 'suno')))
    end,
    false)
$$;

-- Stores a new sign-in (the bootstrap CLI): replaces whatever was there and clears its errors.
create function public.ai_song_suno_store_credential(p_client_id text, p_refresh_token text, p_access_token text,
                                                     p_expires_in integer, p_scope text)
returns jsonb
language plpgsql security definer set search_path = '' as $$
begin
  if p_client_id is null or btrim(p_client_id) = '' or p_refresh_token is null or btrim(p_refresh_token) = '' then
    raise exception 'BAD_REQUEST' using errcode = 'P0001';
  end if;
  insert into public.ai_song_suno_credential as c
    (id, client_id, refresh_token, access_token, access_expires_at, granted_scope, status, refreshed_at)
  values (true, p_client_id, p_refresh_token, nullif(p_access_token, ''),
          case when nullif(p_access_token, '') is not null
               then now() + make_interval(secs => greatest(0, least(coalesce(p_expires_in, 0), 86400))) end,
          nullif(left(coalesce(p_scope, ''), 1000), ''), 'ok', now())
  on conflict (id) do update
    set client_id = excluded.client_id, refresh_token = excluded.refresh_token,
        access_token = excluded.access_token, access_expires_at = excluded.access_expires_at,
        granted_scope = excluded.granted_scope, status = 'ok', last_error = null, last_error_at = null,
        refresh_lease = null, refresh_lease_until = null, refreshed_at = now(), updated_at = now();
  return public.ai_song_suno_status();
end
$$;

-- What the owner (and the worker's readiness check) may see. Never a token.
create function public.ai_song_suno_status() returns jsonb
language sql stable security definer set search_path = '' as $$
  select coalesce((
    select jsonb_build_object(
      'connected', true,
      'status', c.status,
      'has_refresh_token', c.refresh_token is not null,
      'access_expires_at', ai_song_internal.ts(c.access_expires_at),
      'granted_scope', c.granted_scope,
      'last_error', c.last_error,
      'last_error_at', ai_song_internal.ts(c.last_error_at),
      'refreshed_at', ai_song_internal.ts(c.refreshed_at),
      'updated_at', ai_song_internal.ts(c.updated_at))
      from public.ai_song_suno_credential c where c.id),
    jsonb_build_object('connected', false, 'status', 'missing'))
$$;

-- One refresh at a time. Answers 'fresh' (the stored access token has more than a minute left),
-- 'busy' (another worker holds the lease: wait and read again), 'missing', 'broken', or
-- 'refresh' with a lease: the caller refreshes and reports back with the lease.
create function public.ai_song_suno_begin_refresh(p_lease_seconds integer default 60)
returns jsonb
language plpgsql security definer set search_path = '' as $$
declare
  c public.ai_song_suno_credential;
  lease uuid;
begin
  select * into c from public.ai_song_suno_credential where id for update;
  if not found then return jsonb_build_object('state', 'missing'); end if;
  if c.status = 'broken' then return jsonb_build_object('state', 'broken'); end if;
  if c.access_token is not null and c.access_expires_at > now() + interval '60 seconds' then
    return jsonb_build_object('state', 'fresh');
  end if;
  if c.refresh_lease is not null and c.refresh_lease_until > now() then
    return jsonb_build_object('state', 'busy');
  end if;
  if c.refresh_token is null then
    update public.ai_song_suno_credential
       set status = 'broken', last_error = 'no_refresh_token', last_error_at = now(), updated_at = now()
     where id;
    return jsonb_build_object('state', 'broken');
  end if;
  lease := gen_random_uuid();
  update public.ai_song_suno_credential
     set refresh_lease = lease,
         refresh_lease_until = now() + make_interval(secs => greatest(10, least(coalesce(p_lease_seconds, 60), 300)))
   where id;
  return jsonb_build_object('state', 'refresh', 'lease', lease);
end
$$;

-- Saves a refresh's answer in one statement: the new access token and, when the server rotated
-- it, the new refresh token. Kept when the caller still holds the lease, or when the stored refresh
-- token is still the one it spent (p_spent_refresh_token): a rotation is then never thrown away
-- just because the lease lapsed, which would leave only a spent token behind. A newer sign-in or
-- a newer rotation is never overwritten. Another caller's lease is left as it is.
create function public.ai_song_suno_finish_refresh(p_lease uuid, p_access_token text, p_expires_in integer,
                                                   p_refresh_token text default null, p_scope text default null,
                                                   p_spent_refresh_token text default null)
returns boolean
language plpgsql security definer set search_path = '' as $$
begin
  if p_access_token is null or btrim(p_access_token) = '' then
    raise exception 'BAD_REQUEST' using errcode = 'P0001';
  end if;
  update public.ai_song_suno_credential
     set access_token = p_access_token,
         access_expires_at = now() + make_interval(secs => greatest(0, least(coalesce(p_expires_in, 0), 86400))),
         refresh_token = coalesce(nullif(p_refresh_token, ''), refresh_token),
         granted_scope = coalesce(nullif(left(coalesce(p_scope, ''), 1000), ''), granted_scope),
         status = 'ok', last_error = null, last_error_at = null,
         refresh_lease = case when refresh_lease = p_lease then null else refresh_lease end,
         refresh_lease_until = case when refresh_lease = p_lease then null else refresh_lease_until end,
         refreshed_at = now(), updated_at = now()
   where id and (refresh_lease = p_lease
                 or (nullif(p_spent_refresh_token, '') is not null and refresh_token = p_spent_refresh_token));
  return found;
end
$$;

-- A refresh that failed. p_broken (invalid_grant and the like): the sign-in must be done again,
-- unless the stored refresh token is no longer the one spent (p_spent_refresh_token): someone
-- saved a newer one meanwhile, which still works. Otherwise the error is noted and the next caller
-- tries again.
create function public.ai_song_suno_refresh_failed(p_lease uuid, p_error text, p_broken boolean,
                                                   p_spent_refresh_token text default null)
returns boolean
language plpgsql security definer set search_path = '' as $$
begin
  update public.ai_song_suno_credential
     set status = case when coalesce(p_broken, false)
                            and (p_spent_refresh_token is null or refresh_token = p_spent_refresh_token)
                       then 'broken' else status end,
         last_error = left(coalesce(p_error, 'refresh_failed'), 60), last_error_at = now(),
         refresh_lease = null, refresh_lease_until = null, updated_at = now()
   where id and refresh_lease = p_lease;
  return found;
end
$$;

-- The MCP server refused the stored access token: the next caller refreshes.
create function public.ai_song_suno_invalidate_access() returns void
language sql security definer set search_path = '' as $$
  update public.ai_song_suno_credential set access_expires_at = least(access_expires_at, now()), updated_at = now()
   where id and access_expires_at > now()
$$;

-- The Suno settings the adapter reads (no secrets).
create function public.ai_song_suno_config() returns jsonb
language sql stable security definer set search_path = '' as $$
  select jsonb_build_object('songs_playlist_id', s.suno_songs_playlist_id,
                            'uploads_playlist_id', s.suno_uploads_playlist_id,
                            'upload_hosts', to_jsonb(s.suno_upload_hosts))
    from public.ai_song_settings s
$$;

-- ---------------------------------------------------------------- privileges
revoke all on all functions in schema ai_song_internal from public, anon, authenticated;
do $$
declare f text;
begin
  foreach f in array array[
    'public.ai_song_reserve_result(uuid, timestamptz, text, text)',
    'public.ai_song_record_embed_result(uuid, timestamptz, integer, real, text, text, text, text)',
    'public.ai_song_unpublish_claim(uuid, integer)',
    'public.ai_song_unpublish_done(text, text, boolean, text)',
    'public.ai_song_suno_store_credential(text, text, text, integer, text)',
    'public.ai_song_suno_status()',
    'public.ai_song_suno_begin_refresh(integer)',
    'public.ai_song_suno_finish_refresh(uuid, text, integer, text, text, text)',
    'public.ai_song_suno_refresh_failed(uuid, text, boolean, text)',
    'public.ai_song_suno_invalidate_access()',
    'public.ai_song_suno_config()'] loop
    execute format('revoke all on function %s from public, anon, authenticated', f);
    execute format('grant execute on function %s to service_role', f);
  end loop;
end $$;
