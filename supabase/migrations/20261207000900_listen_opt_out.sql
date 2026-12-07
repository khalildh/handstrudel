-- Listen (1.0.3): creators are included by default and can opt out (docs/listen.md, L4).
-- Owner decision 2026-12-07: "include everyone by default, allow people to opt-out".
-- This supersedes the opt-in rule of 20261207000100_listen.sql, which is not edited.
--
-- A post is a track when its creator has not turned off listen_preferences.include_posts
-- (no row = included), the post is not listen_excluded and not a play-along, and the post
-- is visible in feed_videos to the caller. Everything else in listen_tracks() is unchanged;
-- it reads consent only through listen_creator_included(), so only that function changes.
-- Existing rows keep their explicit value: a creator who saved include_posts = false stays out.

-- 1. New rows (the settings screen's first upsert) default to included.
alter table public.listen_preferences alter column include_posts set default true;

-- 2. No row means included. Same signature, language, volatility, definer and search_path.
create or replace function public.listen_creator_included(p_user uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select coalesce((select lp.include_posts from public.listen_preferences lp where lp.user_id = p_user), true)
$$;
revoke all on function public.listen_creator_included(uuid) from public, anon, authenticated;
grant execute on function public.listen_creator_included(uuid) to anon, authenticated, service_role;

comment on function public.listen_creator_included(uuid) is
  'Listen consent (opt-out): true unless the creator saved listen_preferences.include_posts = false.';
