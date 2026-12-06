-- Android push: device_tokens also holds FCM registration tokens, and the dispatcher gets
-- them in their own column so send-push can deliver through FCM next to APNs.
-- iOS clients are unaffected: their two-argument register_device_token call still resolves,
-- their tokens keep the same shape and environment, and `tokens` in the claim is unchanged.

-- ------------------------------------------------------------ device tokens
alter table public.device_tokens
  add column platform text not null default 'ios' check (platform in ('ios', 'android'));

-- APNs tokens are lowercase hex. FCM registration tokens are case-sensitive and use letters,
-- digits, '-', '_' and ':' (about 160 characters today). The length is checked separately
-- because a PostgreSQL regex bound stops at 255, and it is capped at 2048 so that a token
-- always fits the primary-key index (about 2,700 bytes per entry).
alter table public.device_tokens drop constraint device_tokens_token_check;
alter table public.device_tokens add constraint device_tokens_token_check check (
  (platform = 'ios' and token ~ '^[0-9a-f]{64,200}$')
  or (platform = 'android' and token ~ '^[A-Za-z0-9_:-]+$' and char_length(token) between 32 and 2048)
);

-- One function with a defaulted third argument replaces the two-argument one, so a
-- PostgREST call that names only p_token and p_environment (iOS 1.0.2) keeps working.
drop function public.register_device_token(text, text);

create function public.register_device_token(p_token text, p_environment text, p_platform text default 'ios')
returns void
language plpgsql security definer set search_path = '' as $$
declare me uuid := auth.uid();
begin
  if me is null then raise exception 'SIGN_IN_REQUIRED' using errcode = '42501'; end if;
  insert into public.device_tokens (token, user_id, environment, platform)
  values (
    -- Only APNs tokens are case-insensitive hex; lowercasing an FCM token would break it.
    case when p_platform = 'ios' then lower(p_token) else p_token end,
    me,
    -- FCM has no sandbox: Android rows are always 'production', whatever the client sent.
    case when p_platform = 'android' then 'production' else p_environment end,
    p_platform)
  on conflict (token) do update
    set user_id = excluded.user_id, environment = excluded.environment, platform = excluded.platform,
        updated_at = now();
  -- Keep the 10 most recent devices per account.
  delete from public.device_tokens
  where user_id = me and token not in (
    select d.token from public.device_tokens d where d.user_id = me order by d.updated_at desc limit 10);
end
$$;
revoke all on function public.register_device_token(text, text, text) from public, anon;
grant execute on function public.register_device_token(text, text, text) to authenticated;

-- The "has a device" checks in push_internal.enqueue, push_internal.notify_like and
-- push_internal.announce_started_challenges look at device_tokens without a platform or
-- environment filter, so they already count Android devices. Only the claim below filtered
-- by APNs environment.

-- ---------------------------------------------------------------- dispatch
-- The return type gains a column, so the function is dropped and recreated. `tokens` is
-- what it was (the recipient's iOS tokens for the given APNs environment); `android_tokens`
-- is the recipient's FCM tokens, whatever the environment argument. A notification is
-- skipped as having no device only when both would be empty.
drop function public.claim_push_notifications(int, text);

create function public.claim_push_notifications(batch_size int default 100, apns_environment text default 'production')
returns table (id uuid, kind text, actor_username text, actor_count int, video_id uuid,
               comment_body text, video_caption text, challenge_title text, tokens text[],
               android_tokens text[])
language plpgsql security definer set search_path = '' as $$
declare claimed uuid[];
begin
  perform push_internal.announce_started_challenges();

  -- A run that died mid-send: give up rather than risk a duplicate push.
  update public.notifications n set status = 'failed', last_error = 'claim expired'
  where n.status = 'sending' and n.claimed_at < now() - interval '15 minutes';

  with due as (
    select n.id from public.notifications n
    where n.status = 'pending' and n.send_after <= now()
    order by n.send_after
    limit greatest(1, least(batch_size, 500))
    for update skip locked
  ), marked as (
    update public.notifications n set status = 'sending', claimed_at = now(), attempts = n.attempts + 1
    from due where n.id = due.id
    returning n.id
  )
  select coalesce(array_agg(marked.id), '{}') into claimed from marked;

  -- Recheck everything that can change after enqueueing.
  update public.notifications n set status = 'skipped', last_error = 'no longer applies'
  where n.id = any(claimed) and (
    not push_internal.wants(n.recipient_id, n.kind)
    or (n.actor_id is not null and public.is_blocked_between(n.recipient_id, n.actor_id))
    or (n.actor_id is not null and n.kind <> 'challenge' and not exists (
      select 1 from public.profiles p where p.id = n.actor_id and p.username is not null))
    or (n.kind = 'following_post' and not exists (
      select 1 from public.follows f where f.follower_id = n.recipient_id and f.followee_id = n.actor_id))
    or (n.video_id is not null and not exists (
      select 1 from public.videos v where v.id = n.video_id and not v.hidden))
    or (n.comment_id is not null and not exists (
      select 1 from public.comments cm join public.videos v on v.id = cm.video_id
      where cm.id = n.comment_id and not cm.hidden and v.comments_enabled))
    or (n.challenge_id is not null and not exists (
      select 1 from public.weekly_challenges w where w.id = n.challenge_id
        and w.featured and w.starts_at <= now() and w.ends_at > now()))
    or not exists (select 1 from public.device_tokens d
                   where d.user_id = n.recipient_id
                     and (d.platform = 'android'
                          or (d.platform = 'ios' and d.environment = apns_environment))));

  return query
  select n.id, n.kind, p.username::text,
         greatest(1, cardinality(array(
           select a from unnest(n.actor_ids) a
           where not public.is_blocked_between(n.recipient_id, a)
             and exists (select 1 from public.profiles ap where ap.id = a and ap.username is not null))))::int,
         n.video_id, cm.body, v.caption, w.title,
         array(select d.token from public.device_tokens d
               where d.user_id = n.recipient_id and d.platform = 'ios' and d.environment = apns_environment
               order by d.updated_at desc),
         array(select d.token from public.device_tokens d
               where d.user_id = n.recipient_id and d.platform = 'android'
               order by d.updated_at desc)
  from public.notifications n
  left join public.profiles p on p.id = n.actor_id
  left join public.videos v on v.id = n.video_id
  left join public.comments cm on cm.id = n.comment_id
  left join public.weekly_challenges w on w.id = n.challenge_id
  where n.id = any(claimed) and n.status = 'sending';
end
$$;
revoke all on function public.claim_push_notifications(int, text) from public, anon, authenticated;
grant execute on function public.claim_push_notifications(int, text) to service_role;
