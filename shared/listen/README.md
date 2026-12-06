# Listen

`contract.json` pins the Listen contract shared by the backend and the apps (design: `docs/listen.md`):

- `switches`: the two remote-config keys (also in `shared/remote-config/keys.json`). Both default to `false`.
- `rpc`: `public.listen_tracks` parameters, modes, columns, keyset cursors and error codes.
- `consent`: when a post is a track.
- `visibility_cases`: each id is a `-- case:<id>` block in `supabase/tests/database/listen.test.sql`.
- `player`, `player_cases`, `sample_page`, `sample_row_labels`, `strings`, `accessibility_ids`: client behaviour and UI text, read by the iOS and Android unit tests.
