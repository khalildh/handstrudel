-- Crash and ANR diagnostics from the Android app (an uncaught-exception handler and
-- ApplicationExitInfo) go into the same insert-only table as the MetricKit reports.
-- Only the platform check changes: kinds, sizes, grants and policies stay as they are.
alter table public.app_diagnostics drop constraint app_diagnostics_platform_check;
alter table public.app_diagnostics add constraint app_diagnostics_platform_check
  check (platform in ('ios', 'android'));
