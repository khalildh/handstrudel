-- Listen (1.0.3): an audio feed of posted, public videos whose creators opted in.
-- See docs/listen.md. Purely additive: no existing function, view, trigger or
-- constraint is redefined, so publishing, the video feed and moderation are unchanged.
--
-- A post is a track when its creator turned on listen_preferences.include_posts
-- (default off, and off with no row), the post is not listen_excluded and not a
-- play-along, and the post is visible in feed_videos to the caller.
-- listen_tracks() refuses (LISTEN_OFF) unless the remote-config key listen.enabled
-- is true for the caller's platform and app version, so the feature ships off.

-- 1. Per-post opt-out. Constant default, so no table rewrite. Owners may change it
--    (the "edit own videos" policy limits updates to the caller's own posts).
alter table public.videos add column listen_excluded boolean not null default false;
grant update (listen_excluded) on public.videos to authenticated;

-- 2. Account opt-in. Owner-only, mirroring notification_preferences. No row = not included.
create table public.listen_preferences (
  user_id uuid primary key default auth.uid() references public.profiles (id) on delete cascade,
  include_posts boolean not null default false,
  updated_at timestamptz not null default now()
);
alter table public.listen_preferences enable row level security;
revoke all on public.listen_preferences from public, anon, authenticated;
grant select on public.listen_preferences to authenticated;
grant insert (include_posts), update (include_posts) on public.listen_preferences to authenticated;
grant all on public.listen_preferences to service_role;
create policy "read own listen preferences" on public.listen_preferences for select to authenticated
using (user_id = (select auth.uid()));
create policy "create own listen preferences" on public.listen_preferences for insert to authenticated
with check (user_id = (select auth.uid()));
create policy "change own listen preferences" on public.listen_preferences for update to authenticated
using (user_id = (select auth.uid())) with check (user_id = (select auth.uid()));

create function public.listen_touch_preferences() returns trigger
language plpgsql set search_path = '' as $$
begin
  new.updated_at := now();
  return new;
end
$$;
revoke execute on function public.listen_touch_preferences() from public, anon, authenticated;
create trigger touch_listen_preferences before update on public.listen_preferences
  for each row execute function public.listen_touch_preferences();

-- 3. Whether a creator opted in. Definer so listeners can evaluate it without reading
--    the table; it reveals only what Listen itself shows.
create function public.listen_creator_included(p_user uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select coalesce((select lp.include_posts from public.listen_preferences lp where lp.user_id = p_user), false)
$$;
revoke all on function public.listen_creator_included(uuid) from public, anon, authenticated;
grant execute on function public.listen_creator_included(uuid) to anon, authenticated, service_role;

-- 4. Server switch: the highest-priority enabled boolean listen.enabled row for this
--    platform and app version (min/max honoured by app_config_for). Rollout is ignored
--    here; it is applied on the device and gates only the UI.
create function public.listen_enabled_for(p_platform text, p_app_version text) returns boolean
language sql stable security definer set search_path = '' as $$
  select coalesce((select (c.value #>> '{}')::boolean
                     from public.app_config_for(p_platform, p_app_version) c
                    where c.key = 'listen.enabled' and jsonb_typeof(c.value) = 'boolean'
                    order by c.priority desc, c.id desc
                    limit 1), false)
$$;
revoke all on function public.listen_enabled_for(text, text) from public, anon, authenticated;
grant execute on function public.listen_enabled_for(text, text) to anon, authenticated, service_role;

-- 5. Tracks. Built on feed_videos, so visibility equals the video feed's (hidden, bans,
--    blocks both ways, reported_by_me, username set). Security invoker: RLS and the
--    caller's auth.uid() apply. One branch per ordering so each has a plain ORDER BY
--    and row comparison for its keyset cursor.
create function public.listen_tracks(
  p_platform text,
  p_app_version text,
  p_mode text,
  p_creator uuid default null,
  p_after_likes integer default null,
  p_after_created_at timestamptz default null,
  p_after_id uuid default null,
  p_limit integer default 20)
returns table (id uuid, user_id uuid, username text, display_name text, avatar_key text,
               video_key text, thumb_key text, caption text, instrument text, instrument_spec_name text,
               duration_s real, like_count integer, liked_by_me boolean, created_at timestamptz)
language plpgsql stable security invoker set search_path = '' as $$
declare
  lim int := least(greatest(coalesce(p_limit, 20), 1), 30);
begin
  if p_platform is null or p_platform not in ('ios', 'android')
     or public.app_version_parts(p_app_version) is null
     or p_mode is null or p_mode not in ('top', 'latest', 'following', 'creator')
     or (p_mode = 'creator') <> (p_creator is not null)
     or (p_after_id is null) <> (p_after_created_at is null)
     or (p_mode = 'top' and (p_after_id is null) <> (p_after_likes is null))
     or (p_mode <> 'top' and p_after_likes is not null) then
    raise exception 'LISTEN_BAD_REQUEST' using errcode = 'P0001';
  end if;
  if not public.listen_enabled_for(p_platform, p_app_version) then
    raise exception 'LISTEN_OFF' using errcode = 'P0001';
  end if;

  if p_mode = 'top' then
    return query
    select f.id, f.user_id, f.username::text, f.display_name, f.avatar_key, f.video_key, f.thumb_key,
           f.caption, f.instrument, f.instrument_spec_name, f.duration_s, f.like_count, f.liked_by_me,
           f.created_at
      from public.feed_videos f
      join public.videos v on v.id = f.id
     where not v.listen_excluded and not v.is_play_along
       and public.listen_creator_included(f.user_id)
       and f.created_at > now() - interval '30 days'
       and (p_after_id is null
            or (f.like_count, f.created_at, f.id) < (p_after_likes, p_after_created_at, p_after_id))
     order by f.like_count desc, f.created_at desc, f.id desc
     limit lim;
  else
    return query
    select f.id, f.user_id, f.username::text, f.display_name, f.avatar_key, f.video_key, f.thumb_key,
           f.caption, f.instrument, f.instrument_spec_name, f.duration_s, f.like_count, f.liked_by_me,
           f.created_at
      from public.feed_videos f
      join public.videos v on v.id = f.id
     where not v.listen_excluded and not v.is_play_along
       and public.listen_creator_included(f.user_id)
       and (p_mode <> 'creator' or f.user_id = p_creator)
       and (p_mode <> 'following' or exists (
             select 1 from public.follows fo
              where fo.follower_id = (select auth.uid()) and fo.followee_id = f.user_id))
       and (p_after_id is null or (f.created_at, f.id) < (p_after_created_at, p_after_id))
     order by f.created_at desc, f.id desc
     limit lim;
  end if;
end
$$;
revoke all on function public.listen_tracks(text, text, text, uuid, integer, timestamptz, uuid, integer)
  from public, anon, authenticated;
grant execute on function public.listen_tracks(text, text, text, uuid, integer, timestamptz, uuid, integer)
  to anon, authenticated, service_role;
