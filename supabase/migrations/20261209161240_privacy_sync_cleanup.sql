-- Privacy cleanup for public web reads.
-- Apply in Supabase SQL editor / migration pipeline.

-- 1) Remove leaked emails from public participant names.
update public.challenge_participants
set user_name = 'Участник'
where user_name ~* '^[A-Z0-9._%+\-]+@[A-Z0-9.\-]+\.[A-Z]{2,}$';

-- 2) Public/anon should not read user_id from participation rows.
revoke select on table public.challenge_participants from anon;
grant select (challenge_id, user_name, joined_at) on table public.challenge_participants to anon;
grant select (challenge_id, user_id, user_name, joined_at) on table public.challenge_participants to authenticated;

-- 3) Public/anon should not read user_id from reactions.
revoke select on table public.checkin_reactions from anon;
grant select (checkin_id, reaction, created_at, updated_at) on table public.checkin_reactions to anon;
grant select (checkin_id, user_id, reaction, created_at, updated_at) on table public.checkin_reactions to authenticated;
