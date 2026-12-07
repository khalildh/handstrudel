#!/usr/bin/env bash
# Simultaneous requests against the AI song functions. pgTAP runs inside one transaction and
# cannot show that two requests arriving together cannot both take the last unit; this does.
#
#   supabase db start
#   bash supabase/tests/concurrency/ai_song_reserve.sh [database url]
#
# For a local database only. While it runs it changes the AI song settings row (and puts it
# back when it ends) and creates, then deletes, eight test accounts and their jobs.
set -u

DB_URL=${1:-${AI_SONG_TEST_DB_URL:-postgresql://postgres:postgres@127.0.0.1:54322/postgres}}
ROUNDS=${ROUNDS:-5}

host=$(printf '%s' "$DB_URL" | sed -E 's#^[a-z]+://([^@/]*@)?([^:/?]*).*#\2#')
case "$host" in
  127.0.0.1 | localhost | "") ;;
  *) echo "refusing to run against '$host': this script is for a local database only" >&2; exit 2 ;;
esac
case "$DB_URL" in
  *[?\&]host=[!/]*) echo "refusing to run: this script is for a local database only" >&2; exit 2 ;;
esac
command -v psql >/dev/null 2>&1 || { echo "psql is required" >&2; exit 2; }

OUT=$(mktemp -d)
# One-off statements stop at the first error; a session reads its statements from stdin and
# carries on after a refusal, like a client would.
sql() { psql -X -q -t -A -v ON_ERROR_STOP=1 "$DB_URL" "$@"; }
session() { psql -X -q -t -A "$DB_URL"; }
q() { sql -c "$1"; }

uid() { printf 'a15c0000-0000-0000-0000-0000000000%02d' "$1"; }
rid() { printf 'a15c0000-0000-0000-%04d-0000000000%02d' "$1" "$2"; }
OURS="id::text like 'a15c0000-0000-0000-0000-0000000000%'"

SAVED=""
cleanup() {
  if [ -n "$SAVED" ]; then
    psql -X -q -t -A -v saved="$SAVED" "$DB_URL" >/dev/null <<SQL
update public.ai_song_settings s set
  (enabled, provider, tester_ids, paused_reason, paused_at, ios_enabled, min_ios_build, min_contract,
   blocked_regions, requires_plus, free_creations, monthly_allowance, failure_slack, daily_global_cap, hourly_attempts,
   allow_vocals, source_format, min_source_seconds, max_source_seconds)
  = (select o.enabled, o.provider, o.tester_ids, o.paused_reason, o.paused_at, o.ios_enabled, o.min_ios_build,
            o.min_contract, o.blocked_regions, o.requires_plus, o.free_creations, o.monthly_allowance, o.failure_slack,
            o.daily_global_cap, o.hourly_attempts, o.allow_vocals, o.source_format, o.min_source_seconds,
            o.max_source_seconds
       from jsonb_populate_record(null::public.ai_song_settings, :'saved'::jsonb) o);
delete from public.ai_song_jobs where user_id in (select id from public.profiles where $OURS);
delete from auth.users where $OURS;
SQL
  fi
  rm -rf "$OUT"
}
trap cleanup EXIT

fail() {
  echo "FAILED: $*" >&2
  echo "--- what the sessions answered" >&2
  tail -n +1 "$OUT"/* >&2 2>/dev/null
  echo "--- the test accounts' jobs" >&2
  q "select user_id, request_id, status, failure, uploaded_at is not null as uploaded
       from public.ai_song_jobs where user_id in (select id from public.profiles where $OURS) order by created_at" >&2
  exit 1
}
expect() { # $1 what, $2 wanted, $3 actual
  [ "$3" = "$2" ] || fail "$1: wanted $2, got $3"
}

SAVED=$(q "select to_jsonb(s) from public.ai_song_settings s") || { echo "cannot read public.ai_song_settings" >&2; exit 2; }
[ -n "$SAVED" ] || { echo "public.ai_song_settings has no row" >&2; exit 2; }

sql >/dev/null <<SQL || { echo "cannot create the test accounts" >&2; exit 2; }
delete from public.ai_song_jobs where user_id in (select id from public.profiles where $OURS);
delete from auth.users where $OURS;
insert into auth.users (id, email)
select ('a15c0000-0000-0000-0000-0000000000' || lpad(i::text, 2, '0'))::uuid, 'ai-song-concurrency-' || i || '@test.dev'
  from generate_series(1, 8) i;
update public.profiles set username = 'aisongcc_' || right(id::text, 2), accepted_terms_at = now() where $OURS;
insert into public.ai_song_consents (user_id, action, version, text_sha256, platform)
select p.id, 'accepted', s.consent_version, ai_song_internal.consent_hash(s.consent_text), 'ios'
  from public.profiles p, public.ai_song_settings s where p.$OURS;
SQL

# Clears the test accounts' jobs and opens the feature with $1 places left today and a monthly
# allowance of $2. Jobs of other accounts in a developer's database keep their places.
BASE=0
reset() {
  sql >/dev/null <<SQL || fail "reset"
delete from public.ai_song_jobs where user_id in (select id from public.profiles where $OURS);
update public.ai_song_settings set
  enabled = true, provider = 'suno', tester_ids = '{}', paused_reason = null, paused_at = null,
  ios_enabled = true, min_ios_build = 0, min_contract = 1, blocked_regions = '{}', requires_plus = false,
  free_creations = 1, monthly_allowance = $2, failure_slack = 2, hourly_attempts = 1000, allow_vocals = false,
  source_format = 'wav', min_source_seconds = 6, max_source_seconds = 60,
  daily_global_cap = (select ai_song_internal.day_count())::integer + $1;
SQL
  BASE=$(q "select ai_song_internal.day_count()")
  rm -f "$OUT"/*
}
reserve() { # $1 account, $2 request id: the reservation as JSON
  echo "public.ai_song_reserve('$(uid "$1")', '$2', 'ios', 44, 1, 'US', 'lofi', null, true, 'draft', null, 'wav', 7497644, 42.5)"
}
# Every session sleeps until the same instant, then calls.
start_at() { q "select clock_timestamp() + interval '1.5 seconds'"; }
gate() { echo "select pg_sleep(greatest(0, extract(epoch from ('$1'::timestamptz - clock_timestamp())))) as waited \\gset"; }
# Reserve, then submit the upload of the job that reservation returned (if it was not refused).
reserve_and_submit() { # $1 start, $2 account, $3 request id
  gate "$1"
  echo "select $(reserve "$2" "$3")->'job'->>'id' as job \\gset"
  echo "\\if :{?job}"
  echo "select 'submitted ' || coalesce(public.ai_song_mark_uploaded('$(uid "$2")', :'job', true, 42.5)->>'refusal', 'accepted');"
  echo "\\endif"
}
mine() { q "select count(*) from public.ai_song_jobs where user_id in (select id from public.profiles where $OURS) and ($1)"; }

for round in $(seq 1 "$ROUNDS"); do
  # A. The day's last places: eight accounts hold a reservation, three places are left.
  reset 3 3
  for u in $(seq 1 8); do
    q "select $(reserve "$u" "$(rid "$round" "$u")") is not null" >/dev/null || fail "A: reservation $u"
  done
  T=$(start_at)
  for u in $(seq 1 8); do
    { gate "$T"
      echo "select 'answer ' || coalesce(public.ai_song_mark_uploaded('$(uid "$u")', (select id from public.ai_song_jobs where request_id = '$(rid "$round" "$u")'), true, 42.5)->>'refusal', 'accepted');"
    } | session > "$OUT/a$u" 2>&1 &
  done
  wait
  expect "A: answers" 8 "$(cat "$OUT"/a* | grep -c '^answer ')"
  expect "A: jobs queued" 3 "$(mine "status = 'queued'")"
  expect "A: jobs failed as daily_cap" 5 "$(mine "status = 'failed' and failure = 'daily_cap'")"
  expect "A: answers refused with DAILY_CAP" 5 "$(cat "$OUT"/a* | grep -c '^answer DAILY_CAP$')"
  expect "A: places taken today" 3 "$(($(q "select ai_song_internal.day_count()") - BASE))"

  # B. One request sent six times at once is one job.
  reset 20 3
  T=$(start_at)
  for s in $(seq 1 6); do
    { gate "$T"
      echo "select 'answer', r->'job'->>'id', r->>'replayed' from (select $(reserve 1 "$(rid "$round" 1)") as r) x;"
    } | session > "$OUT/b$s" 2>&1 &
  done
  wait
  expect "B: rows" 1 "$(mine true)"
  expect "B: answers" 6 "$(cat "$OUT"/b* | grep -c '^answer|')"
  expect "B: different job ids answered" 1 "$(cat "$OUT"/b* | grep '^answer|' | cut -d'|' -f2 | sort -u | wc -l | tr -d ' ')"
  expect "B: answers marked as replays" 5 "$(cat "$OUT"/b* | grep -c '^answer|.*|true$')"

  # C. The month's last unit: one account, six different requests at once, each then submitted.
  reset 20 1
  T=$(start_at)
  for s in $(seq 1 6); do
    reserve_and_submit "$T" 1 "$(rid "$round" "$s")" | session > "$OUT/c$s" 2>&1 &
  done
  wait
  expect "C: jobs queued" 1 "$(mine "status = 'queued'")"
  expect "C: jobs that are not failed" 1 "$(mine "status <> 'failed'")"
  expect "C: places taken today" 1 "$(($(q "select ai_song_internal.day_count()") - BASE))"

  # D. Mixed: four accounts, three requests each, two places left today, one unit each.
  reset 2 1
  T=$(start_at)
  for u in $(seq 1 4); do
    for s in $(seq 1 3); do
      reserve_and_submit "$T" "$u" "$(rid "$round" "$((u * 10 + s))")" | session > "$OUT/d$u$s" 2>&1 &
    done
  done
  wait
  expect "D: most jobs in the making for one account" 1 "$(q "select coalesce(max(c), 0) from (select count(*) c from public.ai_song_jobs
       where user_id in (select id from public.profiles where $OURS) and status in ('queued', 'generating', 'ready') group by user_id) x")"
  expect "D: places taken today" 2 "$(($(q "select ai_song_internal.day_count()") - BASE))"
  expect "D: reservations left open" 0 "$(mine "status = 'awaiting_upload'")"

  # E. The single free creation (HandStrudel+ required, none confirmed): one account, six
  # different requests at once, each then submitted; the month has room for all of them.
  reset 20 5
  q "update public.ai_song_settings set requires_plus = true, free_creations = 1" >/dev/null || fail "E: settings"
  T=$(start_at)
  for s in $(seq 1 6); do
    reserve_and_submit "$T" 1 "$(rid "$round" "$((50 + s))")" | session > "$OUT/e$s" 2>&1 &
  done
  wait
  expect "E: jobs queued" 1 "$(mine "status = 'queued'")"
  expect "E: jobs that are not failed" 1 "$(mine "status <> 'failed'")"
  expect "E: the queued job took the free path" 1 "$(mine "status = 'queued' and free_trial")"
  # Made: the free creation is used, so the next request without HandStrudel+ is refused.
  q "select ai_song_internal.finish(id, 'ready', null, false) from public.ai_song_jobs
       where user_id = '$(uid 1)' and status = 'queued'" >/dev/null || fail "E: finish"
  expect "E: the next request without HandStrudel+" "PLUS_REQUIRED" \
    "$(printf 'select %s;\n' "$(reserve 1 "$(rid "$round" 59)")" | session 2>&1 | sed -nE 's/.*ERROR: +([A-Z_]+).*/\1/p')"
  echo "round $round: all five scenarios held"
done
echo "ai_song_reserve.sh: every scenario held in $ROUNDS rounds"
