-- Web check-ins, per-goal photo proofs, peer confirmations, and chart preferences.
-- Apply before enabling ChallengeCheckInPanel on Supabase-backed sites.

create table if not exists public.participant_settings (
    user_id uuid primary key references auth.users (id) on delete cascade,
    participant_code text not null default '',
    chart_color text not null default '#2563eb' check (chart_color ~* '^#[0-9a-f]{6}$'),
    updated_at timestamptz not null default now()
);

alter table public.participant_settings enable row level security;
revoke all on table public.participant_settings from anon, authenticated;
grant select (participant_code, chart_color) on table public.participant_settings to anon;
grant select, insert, update, delete on table public.participant_settings to authenticated;

drop policy if exists "Chart colors are public" on public.participant_settings;
create policy "Chart colors are public"
on public.participant_settings for select
to anon, authenticated
using (true);

drop policy if exists "Users can create own chart settings" on public.participant_settings;
create policy "Users can create own chart settings"
on public.participant_settings for insert
to authenticated
with check ((select auth.uid()) = user_id);

drop policy if exists "Users can update own chart settings" on public.participant_settings;
create policy "Users can update own chart settings"
on public.participant_settings for update
to authenticated
using ((select auth.uid()) = user_id)
with check ((select auth.uid()) = user_id);

drop policy if exists "Users can delete own chart settings" on public.participant_settings;
create policy "Users can delete own chart settings"
on public.participant_settings for delete
to authenticated
using ((select auth.uid()) = user_id);

create table if not exists public.challenge_checkins (
    id uuid primary key default gen_random_uuid(),
    challenge_id text not null,
    user_id uuid not null references auth.users (id) on delete cascade,
    participant_code text not null default '',
    participant_name text not null default '',
    checkin_date date not null,
    results jsonb not null default '[]'::jsonb check (jsonb_typeof(results) = 'array'),
    note text not null default '',
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    unique (challenge_id, user_id, checkin_date)
);

create table if not exists public.challenge_checkin_confirmations (
    checkin_id uuid not null references public.challenge_checkins (id) on delete cascade,
    goal_id text not null,
    confirmer_id uuid not null references auth.users (id) on delete cascade,
    confirmer_code text not null default '',
    confirmer_name text not null default '',
    actual double precision not null check (actual > 0),
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    primary key (checkin_id, goal_id, confirmer_id)
);

comment on table public.challenge_checkins is
    'Web check-ins per challenge participant/day. Results are JSON; proofs are references in Supabase Storage.';
comment on table public.challenge_checkin_confirmations is
    'Per-goal confirmations from other challenge participants; actual snapshots the confirmed value.';

alter table public.challenge_checkins enable row level security;
alter table public.challenge_checkin_confirmations enable row level security;

revoke all on table public.challenge_checkins from anon, authenticated;
revoke all on table public.challenge_checkin_confirmations from anon, authenticated;

grant select, insert, update, delete on table public.challenge_checkins to authenticated;
grant select, insert, update, delete on table public.challenge_checkin_confirmations to authenticated;

create index if not exists challenge_checkins_challenge_date_idx
    on public.challenge_checkins using btree (challenge_id, checkin_date);
create index if not exists challenge_checkins_user_idx
    on public.challenge_checkins using btree (user_id);
create index if not exists challenge_checkin_confirmations_checkin_idx
    on public.challenge_checkin_confirmations using btree (checkin_id);
create index if not exists challenge_checkin_confirmations_confirmer_idx
    on public.challenge_checkin_confirmations using btree (confirmer_id);

-- A logged-in challenge participant can read check-ins for their challenges.
drop policy if exists "Challenge participants can read check-ins" on public.challenge_checkins;
create policy "Challenge participants can read check-ins"
on public.challenge_checkins for select
to authenticated
using (
    (select auth.uid()) = user_id
    or exists (
        select 1 from public.challenge_participants cp
        where cp.challenge_id = challenge_checkins.challenge_id
          and cp.user_id = (select auth.uid())
    )
);

drop policy if exists "Participants can create own check-ins" on public.challenge_checkins;
create policy "Participants can create own check-ins"
on public.challenge_checkins for insert
to authenticated
with check (
    (select auth.uid()) = user_id
    and exists (
        select 1 from public.challenge_participants cp
        where cp.challenge_id = challenge_checkins.challenge_id
          and cp.user_id = (select auth.uid())
    )
);

drop policy if exists "Participants can update own check-ins" on public.challenge_checkins;
create policy "Participants can update own check-ins"
on public.challenge_checkins for update
to authenticated
using ((select auth.uid()) = user_id)
with check (
    (select auth.uid()) = user_id
    and exists (
        select 1 from public.challenge_participants cp
        where cp.challenge_id = challenge_checkins.challenge_id
          and cp.user_id = (select auth.uid())
    )
);

drop policy if exists "Participants can delete own check-ins" on public.challenge_checkins;
create policy "Participants can delete own check-ins"
on public.challenge_checkins for delete
to authenticated
using ((select auth.uid()) = user_id);

-- Read confirmations for check-ins visible to the current participant.
drop policy if exists "Challenge participants can read confirmations" on public.challenge_checkin_confirmations;
create policy "Challenge participants can read confirmations"
on public.challenge_checkin_confirmations for select
to authenticated
using (
    exists (
        select 1 from public.challenge_checkins ci
        where ci.id = challenge_checkin_confirmations.checkin_id
          and (
              ci.user_id = (select auth.uid())
              or exists (
                  select 1 from public.challenge_participants cp
                  where cp.challenge_id = ci.challenge_id
                    and cp.user_id = (select auth.uid())
              )
          )
    )
);

-- A participant can confirm somebody else's result only for a challenge they joined.
drop policy if exists "Participants can confirm other check-ins" on public.challenge_checkin_confirmations;
create policy "Participants can confirm other check-ins"
on public.challenge_checkin_confirmations for insert
to authenticated
with check (
    confirmer_id = (select auth.uid())
    and exists (
        select 1 from public.challenge_checkins ci
        where ci.id = challenge_checkin_confirmations.checkin_id
          and ci.user_id <> (select auth.uid())
          and exists (
              select 1 from public.challenge_participants cp
              where cp.challenge_id = ci.challenge_id
                and cp.user_id = (select auth.uid())
          )
    )
);

drop policy if exists "Participants can change own confirmations" on public.challenge_checkin_confirmations;
create policy "Participants can change own confirmations"
on public.challenge_checkin_confirmations for update
to authenticated
using (confirmer_id = (select auth.uid()))
with check (
    confirmer_id = (select auth.uid())
    and exists (
        select 1 from public.challenge_checkins ci
        where ci.id = challenge_checkin_confirmations.checkin_id
          and ci.user_id <> (select auth.uid())
          and exists (
              select 1 from public.challenge_participants cp
              where cp.challenge_id = ci.challenge_id
                and cp.user_id = (select auth.uid())
          )
    )
);

drop policy if exists "Participants can remove own confirmations" on public.challenge_checkin_confirmations;
create policy "Participants can remove own confirmations"
on public.challenge_checkin_confirmations for delete
to authenticated
using (confirmer_id = (select auth.uid()));

-- Photo proofs. Public reads mirror published check-in proofs; writes are per-user.
insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values (
    'challenge-checkins',
    'challenge-checkins',
    true,
    41943040,
    array['image/jpeg', 'image/png', 'image/webp', 'image/heic', 'image/heif']
)
on conflict (id) do update
set public = excluded.public,
    file_size_limit = excluded.file_size_limit,
    allowed_mime_types = excluded.allowed_mime_types;

drop policy if exists "Challenge check-in photos are public" on storage.objects;
create policy "Challenge check-in photos are public"
on storage.objects for select
to anon, authenticated
using (bucket_id = 'challenge-checkins');

drop policy if exists "Users can upload own check-in photos" on storage.objects;
create policy "Users can upload own check-in photos"
on storage.objects for insert
to authenticated
with check (
    bucket_id = 'challenge-checkins'
    and (storage.foldername(name))[1] = (select auth.uid())::text
);

drop policy if exists "Users can update own check-in photos" on storage.objects;
create policy "Users can update own check-in photos"
on storage.objects for update
to authenticated
using (
    bucket_id = 'challenge-checkins'
    and (storage.foldername(name))[1] = (select auth.uid())::text
)
with check (
    bucket_id = 'challenge-checkins'
    and (storage.foldername(name))[1] = (select auth.uid())::text
);

drop policy if exists "Users can delete own check-in photos" on storage.objects;
create policy "Users can delete own check-in photos"
on storage.objects for delete
to authenticated
using (
    bucket_id = 'challenge-checkins'
    and (storage.foldername(name))[1] = (select auth.uid())::text
);
