# Listen

`contract.json` pins the Listen contract shared by the backend and the apps (design: `docs/listen.md`):

- `switches`: the two remote-config keys (also in `shared/remote-config/keys.json`). Both default to `false`.
- `rpc`: `public.listen_tracks` parameters, modes, columns, keyset cursors and error codes.
- `consent`: when a post is a track (opt-out since 2026-12-07: no `listen_preferences` row means included).
- `visibility_cases`: each id is a `-- case:<id>` block in `supabase/tests/database/listen.test.sql`.
- `notice`, `notice_cases`: the one-time "Your posts are in Listen" notice (when to show it, how it is remembered), for the iOS and Android unit tests.
- `player`, `player_cases`, `sample_page`, `sample_row_labels`, `strings`, `accessibility_ids`: client behaviour and UI text, read by the iOS and Android unit tests.
