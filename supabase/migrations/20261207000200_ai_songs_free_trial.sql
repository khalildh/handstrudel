-- AI songs, one free creation then HandStrudel+ (docs/ai-songs.md 2.7, 4.2, 5.3, 5.6, 8.3, 15.12).
--
-- Owner decision of 2026-12-07: AI songs are a HandStrudel+ (subscription) feature. Every account
-- gets `free_creations` (1) AI songs for its whole life without HandStrudel+; after that, while
-- `requires_plus` is true, creating needs HandStrudel+, whose members get `monthly_allowance` (5)
-- AI songs per UTC month.
--
--   * The free creations are counted from the job rows exactly like the month: AI songs that were
--     queued and have not failed (`used`), and a bound on requests sent to the provider whatever
--     their outcome (`free_creations + failure_slack`). A free creation that failed before or
--     without making a song (5.7) does not use it up. Every AI song the account ever made counts,
--     whether it was made with HandStrudel+ or not, so cancelling HandStrudel+ gives nothing back.
--   * `ai_song_reserve` gains `p_plus`: the Edge Function passes true only after RevenueCat
--     confirmed HandStrudel+ (8.3). Without it, while `requires_plus` is true, the reservation is
--     refused with PLUS_REQUIRED once no free creation is left. The check runs under the account
--     lock, after every other refusal, in the same transaction that inserts the job; at most one
--     reservation per account is open and only a reservation can become queued (5.6), so two
--     requests at once can never both take the single free creation.
--   * `ai_song_status` gains `free_remaining` and `plus_active` in the signed-in answer (additive,
--     contract 1 stays; the signed-out answers keep their exact key sets, and a missing key reads
--     as 0 / false).
--   * `monthly_allowance` defaults to 5; a row still at the old shipped default of 3 is moved to 5.
--
-- Ships unchanged for players: `requires_plus` stays false (and `enabled` false, `provider`
-- 'none'), so nobody sees a difference until the owner runs the statement of section 13:
--   update public.ai_song_settings set requires_plus = true, free_creations = 1, monthly_allowance = 5;

-- ---------------------------------------------------------------- settings
alter table public.ai_song_settings
  alter column monthly_allowance set default 5,
  -- AI songs an account may make in its whole life without HandStrudel+ while requires_plus is true.
  add column free_creations integer not null default 1 check (free_creations between 0 and 1000);

-- Only an allowance still at the old shipped default is raised; one the owner chose is kept.
update public.ai_song_settings set monthly_allowance = 5, updated_at = now() where monthly_allowance = 3;

-- Which reservations took the free path (requires_plus on, no HandStrudel+ confirmed). For the
-- owner's queries only (15.12); nothing counts by it.
alter table public.ai_song_jobs add column free_trial boolean not null default false;

-- ---------------------------------------------------------------- counting
-- The free creations left for an account: the month's formula (4.2) over the account's whole life.
-- 0 while HandStrudel+ is not required (then nothing is free or paid: everyone has the month).
create function ai_song_internal.free_remaining(s public.ai_song_settings, p_user uuid)
returns integer language sql stable set search_path = '' as $$
  select case
    when p_user is null or not s.requires_plus then 0
    else greatest(0, least(
      s.free_creations - (select count(*) from public.ai_song_jobs
                           where user_id = p_user and uploaded_at is not null
                             and status in ('queued', 'generating', 'ready'))::integer,
      s.free_creations + s.failure_slack - (select count(*) from public.ai_song_jobs
                                             where user_id = p_user and submit_started_at is not null)::integer))
  end
$$;

-- The server's view of HandStrudel+: its newest RevenueCat lookup for the account (8.3) in the last
-- day found it. Display only; `create` asks RevenueCat itself (or uses its 10-minute cache).
create function ai_song_internal.plus_seen(p_user uuid)
returns boolean language sql stable set search_path = '' as $$
  select coalesce((select c.has_plus from public.ai_song_plus_checks c
                    where c.user_id = p_user and c.checked_at > now() - interval '1 day'
                    order by c.id desc limit 1), false)
$$;

-- ---------------------------------------------------------------- status (4.2)
create or replace function public.ai_song_status(p_platform text, p_build integer, p_contract integer, p_region text default null)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare
  u uuid := auth.uid();
  s public.ai_song_settings;
  c public.ai_song_consents;
  avail boolean;
  day_full boolean;
  day_resets text;
  source jsonb;
  used integer;
  sent integer;
  accepted boolean;
begin
  select * into s from public.ai_song_settings;
  avail := ai_song_internal.available(s, u, p_platform, p_build, p_contract, p_region);
  if u is null and not avail then
    return jsonb_build_object('contract', 1, 'available', false, 'signed_in', false, 'library', false);
  end if;
  day_full := ai_song_internal.day_count() >= s.daily_global_cap;
  day_resets := ai_song_internal.ts(ai_song_internal.day_start() + interval '1 day');
  source := jsonb_build_object(
    'format', s.source_format,
    'content_type', case s.source_format when 'wav' then 'audio/wav' else 'audio/mp4' end,
    'min_seconds', s.min_source_seconds, 'max_seconds', s.max_source_seconds,
    'max_bytes', ai_song_internal.max_source_bytes(s.source_format));
  if u is null then
    return jsonb_build_object('contract', 1, 'available', true, 'signed_in', false, 'library', false,
      'daily_capacity', case when day_full then 'full' else 'open' end, 'daily_resets_at', day_resets,
      'source', source, 'copy', s.copy);
  end if;

  perform ai_song_internal.expire_stale(u);
  select * into c from public.ai_song_consents where user_id = u order by id desc limit 1;
  accepted := found and c.action = 'accepted' and c.version = s.consent_version;
  select count(*) into used from public.ai_song_jobs
   where user_id = u and uploaded_at >= ai_song_internal.month_start()
     and status in ('queued', 'generating', 'ready');
  select count(*) into sent from public.ai_song_jobs
   where user_id = u and submit_started_at >= ai_song_internal.month_start();

  return jsonb_build_object(
    'contract', 1,
    'available', avail,
    'signed_in', true,
    'library', ai_song_internal.build_supported(s, p_platform, p_build, p_contract) and s.library_enabled
               and exists (select 1 from public.ai_song_jobs
                            where user_id = u and uploaded_at is not null and deleted_at is null),
    'requires_plus', s.requires_plus,
    'free_remaining', ai_song_internal.free_remaining(s, u),
    'plus_active', ai_song_internal.plus_seen(u),
    'consent', jsonb_build_object(
      'version', s.consent_version, 'accepted', accepted,
      'accepted_at', case when accepted then ai_song_internal.ts(c.created_at) end,
      'title', s.consent_text->'title', 'body', s.consent_text->'body',
      'agree', s.consent_text->'agree', 'links', s.consent_text->'links'),
    'allowance', jsonb_build_object(
      'limit', s.monthly_allowance, 'used', used,
      'remaining', greatest(0, least(s.monthly_allowance - used, s.monthly_allowance + s.failure_slack - sent)),
      'resets_at', ai_song_internal.ts(ai_song_internal.month_start() + interval '1 month')),
    'daily_capacity', case when day_full then 'full' else 'open' end,
    'daily_resets_at', day_resets,
    'active_job', (select jsonb_build_object('id', j.id, 'source_id', j.source_id,
                                             'created_at', ai_song_internal.ts(j.created_at))
                     from public.ai_song_jobs j
                    where j.user_id = u and j.status in ('queued', 'generating')
                    order by j.created_at desc limit 1),
    'vocals', s.allow_vocals,
    'save', s.allow_save,
    'share', s.allow_share,
    'source', source,
    'style', jsonb_build_object('text_min', 3, 'text_max', 120,
      'presets', coalesce((select jsonb_agg(jsonb_build_object('id', p.id, 'label', p.label) order by p.position, p.id)
                             from public.ai_song_presets p where p.enabled), '[]'::jsonb)),
    'copy', s.copy,
    'poll_seconds', s.poll_seconds);
exception when others then
  -- Never an error to the apps: anything unexpected reads as "not available".
  return jsonb_build_object('contract', 1, 'available', false, 'signed_in', u is not null, 'library', false);
end
$$;

-- ---------------------------------------------------------------- reserve (5.6)
-- Same as 20261206000000 except `p_plus` and the free-creation check after DAILY_CAP.
drop function public.ai_song_reserve(uuid, uuid, text, integer, integer, text, text, text, boolean, text, uuid,
                                     text, integer, real, boolean);
create function public.ai_song_reserve(
  p_user uuid, p_request uuid, p_platform text, p_build integer, p_contract integer, p_region text,
  p_preset text, p_text text, p_instrumental boolean,
  p_source_kind text, p_source_id uuid, p_format text, p_bytes integer, p_seconds real,
  p_dry_run boolean default false, p_plus boolean default false)
returns jsonb
language plpgsql security definer set search_path = '' as $$
declare
  s public.ai_song_settings;
  j public.ai_song_jobs;
  preset public.ai_song_presets;
  month_start timestamptz := ai_song_internal.month_start();
  free_left integer;
begin
  if p_user is null or p_request is null then
    raise exception 'BAD_REQUEST' using errcode = 'P0001';
  end if;
  -- One reservation at a time per account.
  perform pg_advisory_xact_lock(hashtextextended('ai_song:' || p_user::text, 0));
  perform ai_song_internal.expire_stale(p_user);

  -- Replay: the same request id answers with the same job and never counts twice.
  select * into j from public.ai_song_jobs where user_id = p_user and request_id = p_request;
  if found then
    if j.deleted_at is not null then raise exception 'NOT_FOUND' using errcode = 'P0001'; end if;
    if j.status = 'awaiting_upload' and not p_dry_run then
      update public.ai_song_jobs set upload_url_expires_at = now() + interval '11 minutes'
       where id = j.id returning * into j;
    end if;
    return jsonb_build_object('replayed', true, 'dry_run', p_dry_run, 'job', ai_song_internal.job_json(j),
                              'source', jsonb_build_object('format', j.source_format, 'bytes', j.source_bytes));
  end if;

  select * into s from public.ai_song_settings;
  if s.min_contract > 1 then
    raise exception 'UPDATE_REQUIRED' using errcode = 'P0001';
  end if;
  if not ai_song_internal.available(s, p_user, p_platform, p_build, p_contract, p_region) then
    raise exception 'AI_SONG_UNAVAILABLE' using errcode = 'P0001';
  end if;
  if not exists (select 1 from public.profiles p
                  where p.id = p_user and p.username is not null and p.accepted_terms_at is not null) then
    raise exception 'PROFILE_REQUIRED' using errcode = 'P0001';
  end if;
  if not ai_song_internal.has_consent(p_user, s.consent_version) then
    raise exception 'CONSENT_REQUIRED' using errcode = 'P0001';
  end if;
  if p_instrumental is null or (not p_instrumental and not s.allow_vocals) then
    raise exception 'VOCALS_UNAVAILABLE' using errcode = 'P0001';
  end if;
  if p_source_kind is distinct from 'draft' or p_format is distinct from s.source_format then
    raise exception 'SOURCE_FORMAT' using errcode = 'P0001';
  end if;
  if p_bytes is null or p_bytes < 1024 or p_bytes > ai_song_internal.max_source_bytes(p_format) then
    raise exception 'SOURCE_TOO_LARGE' using errcode = 'P0001';
  end if;
  if p_seconds is null or p_seconds < s.min_source_seconds - 0.25 then
    raise exception 'SOURCE_TOO_SHORT' using errcode = 'P0001';
  end if;
  if p_seconds > s.max_source_seconds + 1 then
    raise exception 'SOURCE_TOO_LONG' using errcode = 'P0001';
  end if;
  if (p_preset is null) = (p_text is null) then
    raise exception 'STYLE_INVALID' using errcode = 'P0001';
  end if;
  if p_preset is not null then
    select * into preset from public.ai_song_presets where id = p_preset and enabled;
    if not found then raise exception 'STYLE_INVALID' using errcode = 'P0001'; end if;
  elsif char_length(p_text) not between 3 and 120 then
    raise exception 'STYLE_INVALID' using errcode = 'P0001';
  elsif ai_song_internal.style_blocked(p_text) then
    raise exception 'STYLE_BLOCKED' using errcode = 'P0001';
  end if;

  if exists (select 1 from public.ai_song_jobs
              where user_id = p_user and status in ('queued', 'generating')) then
    raise exception 'ANOTHER_IN_PROGRESS' using errcode = 'P0001';
  end if;
  if (select count(*) from public.ai_song_jobs
       where user_id = p_user and created_at > now() - interval '1 hour') >= s.hourly_attempts then
    raise exception 'RATE_LIMITED' using errcode = 'P0001';
  end if;
  -- The allowance: AI songs made this month, and (whatever their outcome) requests sent to the provider.
  if (select count(*) from public.ai_song_jobs
       where user_id = p_user and uploaded_at >= month_start
         and status in ('queued', 'generating', 'ready')) >= s.monthly_allowance
     or (select count(*) from public.ai_song_jobs
          where user_id = p_user and submit_started_at >= month_start)
        >= s.monthly_allowance + s.failure_slack then
    raise exception 'ALLOWANCE_USED' using errcode = 'P0001';
  end if;
  -- Early answer only. The day's place is taken in ai_song_mark_uploaded, under the global lock.
  if ai_song_internal.day_count() >= s.daily_global_cap then
    raise exception 'DAILY_CAP' using errcode = 'P0001';
  end if;

  -- The free creations (0 while HandStrudel+ is not required). Counted under the account lock.
  free_left := ai_song_internal.free_remaining(s, p_user);

  if p_dry_run then
    -- The handler asks RevenueCat only when this is 0 and HandStrudel+ is required (8.3).
    return jsonb_build_object('replayed', false, 'dry_run', true, 'provider', s.provider,
                              'requires_plus', s.requires_plus,
                              'plus_counts_promotional', s.plus_counts_promotional,
                              'free_remaining', free_left);
  end if;

  -- HandStrudel+ required: without a membership confirmed by the handler, only a free creation.
  if s.requires_plus and not coalesce(p_plus, false) and free_left <= 0 then
    raise exception 'PLUS_REQUIRED' using errcode = 'P0001';
  end if;

  -- An upload the app abandoned must not linger. (At most one reservation per account is open.)
  update public.ai_song_jobs
     set status = 'failed', failure = 'canceled', finished_at = date_trunc('milliseconds', now())
   where user_id = p_user and status = 'awaiting_upload';

  insert into public.ai_song_jobs (user_id, request_id, provider, platform, consent_version,
      style_preset, style_label, style_text, style_prompt, instrumental,
      source_kind, source_id, source_format, source_bytes, source_seconds, upload_url_expires_at, free_trial)
  values (p_user, p_request, s.provider, p_platform, s.consent_version,
      p_preset, coalesce(preset.label, 'Your own'), p_text, coalesce(preset.prompt, p_text), p_instrumental,
      'draft', p_source_id, p_format, p_bytes, p_seconds, now() + interval '11 minutes',
      s.requires_plus and not coalesce(p_plus, false))
  returning * into j;
  return jsonb_build_object('replayed', false, 'dry_run', false, 'job', ai_song_internal.job_json(j),
                            'source', jsonb_build_object('format', j.source_format, 'bytes', j.source_bytes));
end
$$;

-- ---------------------------------------------------------------- privileges
revoke all on function ai_song_internal.free_remaining(public.ai_song_settings, uuid) from public, anon, authenticated;
revoke all on function ai_song_internal.plus_seen(uuid) from public, anon, authenticated;
revoke all on function public.ai_song_status(text, integer, integer, text) from public, anon, authenticated;
grant execute on function public.ai_song_status(text, integer, integer, text) to anon, authenticated;
revoke all on function public.ai_song_reserve(uuid, uuid, text, integer, integer, text, text, text, boolean, text,
                                              uuid, text, integer, real, boolean, boolean)
  from public, anon, authenticated;
grant execute on function public.ai_song_reserve(uuid, uuid, text, integer, integer, text, text, text, boolean, text,
                                                 uuid, text, integer, real, boolean, boolean)
  to service_role;
