-- Validates the notifications kind check that 20261206000000_ai_songs.sql re-added NOT VALID.
-- Kept in its own migration so it runs in its own transaction: VALIDATE CONSTRAINT takes only a
-- SHARE UPDATE EXCLUSIVE lock, so pushes, likes and comments keep inserting notifications while
-- the existing rows are checked.
alter table public.notifications validate constraint notifications_kind_check;
