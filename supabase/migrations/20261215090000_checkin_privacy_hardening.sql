-- Усиление веб-отметок, подтверждений, участия и настроек графика.
-- Применять после 20261210170000_challenge_checkins.sql.

-- 1) Автоматический отзыв подтверждений при изменении результатов отметки.
--    Раньше это делал клиент через DELETE, но RLS разрешает удалять только
--    подтвердившему (confirmer_id = auth.uid()), поэтому запрос владельца отметки
--    удалял 0 строк. Триггер выполняется с правами владельца функции.
create or replace function public.revoke_stale_checkin_confirmations()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
begin
    delete from public.challenge_checkin_confirmations c
    where c.checkin_id = new.id
      and not exists (
          select 1
          from jsonb_array_elements(coalesce(new.results, '[]'::jsonb)) elem
          where elem->>'goalId' = c.goal_id
            and abs(coalesce((elem->>'actual')::double precision, -1) - c.actual) < 0.0001
      );
    return new;
end;
$$;

drop trigger if exists trg_revoke_stale_checkin_confirmations on public.challenge_checkins;
create trigger trg_revoke_stale_checkin_confirmations
after update of results on public.challenge_checkins
for each row execute function public.revoke_stale_checkin_confirmations();

-- 2) Серверная валидация веб-отметок (даты, диапазонов, размеров, имён).
create or replace function public.validate_challenge_checkin()
returns trigger
language plpgsql
set search_path = public
as $$
declare
    item jsonb;
    actual_value double precision;
    goal_value text;
begin
    if new.checkin_date is null || new.checkin_date > current_date then
        raise exception 'checkin_date cannot be in the future' using errcode = '22023';
    end if;
    if jsonb_typeof(coalesce(new.results, '[]'::jsonb)) <> 'array' then
        raise exception 'results must be an array' using errcode = '22023';
    end if;
    if jsonb_array_length(coalesce(new.results, '[]'::jsonb)) > 50 then
        raise exception 'too many results' using errcode = '22023';
    end if;
    for item in select value from jsonb_array_elements(coalesce(new.results, '[]'::jsonb)) loop
        if jsonb_typeof(item) <> 'object' then
            raise exception 'result item must be an object' using errcode = '22023';
        end if;
        goal_value := coalesce(item->>'goalId', '');
        if char_length(goal_value) = 0 or char_length(goal_value) > 160 then
            raise exception 'invalid goalId' using errcode = '22023';
        end if;
        begin
            actual_value := (item->>'actual')::double precision;
        exception when others then
            raise exception 'invalid actual value' using errcode = '22023';
        end;
        if actual_value is null or actual_value < 0 or actual_value > 10000000 then
            raise exception 'actual value is out of range' using errcode = '22023';
        end if;
        if coalesce(jsonb_typeof(item->'attachments'), 'array') <> 'array' then
            raise exception 'attachments must be an array' using errcode = '22023';
        end if;
        if jsonb_array_length(coalesce(item->'attachments', '[]'::jsonb)) > 10 then
            raise exception 'too many attachments' using errcode = '22023';
        end if;
    end loop;
    if char_length(coalesce(new.note, '')) > 2000 then
        raise exception 'note is too long' using errcode = '22023';
    end if;
    if char_length(coalesce(new.participant_name, '')) > 120 then
        raise exception 'participant_name is too long' using errcode = '22023';
    end if;
    if char_length(coalesce(new.participant_code, '')) > 80 then
        raise exception 'participant_code is too long' using errcode = '22023';
    end if;
    new.participant_name := coalesce(nullif(trim(new.participant_name), ''), 'Участник');
    new.updated_at := now();
    return new;
end;
$$;

drop trigger if exists trg_validate_challenge_checkin on public.challenge_checkins;
create trigger trg_validate_challenge_checkin
before insert or update on public.challenge_checkins
for each row execute function public.validate_challenge_checkin();

-- 3) Серверная валидация подтверждений: цель и значение должны совпадать с отметкой.
create or replace function public.validate_checkin_confirmation()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
declare
    owner_id uuid;
    stored_actual double precision;
begin
    select ci.user_id,
           (elem->>'actual')::double precision
      into owner_id, stored_actual
      from public.challenge_checkins ci
      cross join lateral jsonb_array_elements(coalesce(ci.results, '[]'::jsonb)) elem
     where ci.id = new.checkin_id
       and elem->>'goalId' = new.goal_id
     limit 1;

    if owner_id is null then
        raise exception 'checkin or goal not found' using errcode = '22023';
    end if;
    if owner_id = new.confirmer_id then
        raise exception 'cannot confirm own check-in' using errcode = '42501';
    end if;
    if stored_actual is null or abs(stored_actual - new.actual) >= 0.0001 then
        raise exception 'confirmed value does not match check-in result' using errcode = '22023';
    end if;
    if char_length(coalesce(new.confirmer_name, '')) > 120 then
        raise exception 'confirmer_name is too long' using errcode = '22023';
    end if;
    if char_length(coalesce(new.confirmer_code, '')) > 80 then
        raise exception 'confirmer_code is too long' using errcode = '22023';
    end if;
    new.confirmer_name := coalesce(nullif(trim(new.confirmer_name), ''), 'Участник');
    new.updated_at := now();
    return new;
end;
$$;

drop trigger if exists trg_validate_checkin_confirmation on public.challenge_checkin_confirmations;
create trigger trg_validate_checkin_confirmation
before insert or update on public.challenge_checkin_confirmations
for each row execute function public.validate_checkin_confirmation();

-- Запрещаем переносить подтверждение на другую отметку/цель/пользователя.
create or replace function public.prevent_confirmation_key_change()
returns trigger
language plpgsql
set search_path = public
as $$
begin
    if new.checkin_id <> old.checkin_id
       or new.goal_id <> old.goal_id
       or new.confirmer_id <> old.confirmer_id then
        raise exception 'confirmation keys are immutable' using errcode = '22023';
    end if;
    return new;
end;
$$;

drop trigger if exists trg_prevent_confirmation_key_change on public.challenge_checkin_confirmations;
create trigger trg_prevent_confirmation_key_change
before update on public.challenge_checkin_confirmations
for each row execute function public.prevent_confirmation_key_change();

-- 4) Участие: лимит длины имени и неизменяемость ключа.
create or replace function public.validate_challenge_participant()
returns trigger
language plpgsql
set search_path = public
as $$
begin
    if char_length(coalesce(new.user_name, '')) > 120 then
        raise exception 'user_name is too long' using errcode = '22023';
    end if;
    if char_length(coalesce(new.challenge_id, '')) = 0 or char_length(new.challenge_id) > 160 then
        raise exception 'invalid challenge_id' using errcode = '22023';
    end if;
    new.user_name := coalesce(nullif(trim(new.user_name), ''), 'Участник');
    if tg_op = 'UPDATE' and (new.challenge_id <> old.challenge_id or new.user_id <> old.user_id) then
        raise exception 'participation keys are immutable' using errcode = '22023';
    end if;
    return new;
end;
$$;

drop trigger if exists trg_validate_challenge_participant on public.challenge_participants;
create trigger trg_validate_challenge_participant
before insert or update on public.challenge_participants
for each row execute function public.validate_challenge_participant();

-- 5) Реакции: ограничение длины идентификатора отметки.
do $$
begin
    if not exists (
        select 1 from pg_constraint
        where conname = 'checkin_reactions_checkin_id_length'
          and conrelid = 'public.checkin_reactions'::regclass
    ) then
        alter table public.checkin_reactions
            add constraint checkin_reactions_checkin_id_length
            check (char_length(checkin_id) between 1 and 200);
    end if;
end;
$$;

-- 6) Настройки графика: authenticated больше не читает user_id чужих строк,
--    participant_code уникален (цвет нельзя переопределить чужим кодом).
revoke select on table public.participant_settings from authenticated;
grant select (participant_code, chart_color) on table public.participant_settings to authenticated;

update public.participant_settings
set participant_code = participant_code || '-' || left(user_id::text, 6)
where participant_code <> ''
  and participant_code in (
      select participant_code from public.participant_settings
      where participant_code <> ''
      group by participant_code having count(*) > 1
  );

create unique index if not exists participant_settings_code_unique
    on public.participant_settings (lower(participant_code))
    where participant_code <> '';
