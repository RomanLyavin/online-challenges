-- Сохранение цвета графика через SECURITY DEFINER RPC.
-- После миграции 20261215090000 у authenticated отозван SELECT на user_id
-- таблицы participant_settings (чтобы не раскрывать чужие UUID), из-за чего
-- прямой PostgREST upsert с on_conflict=user_id падает с permission denied.
-- Функция проверяет auth.uid(), валидирует цвет/код и пишет только свою строку.

create or replace function public.save_participant_chart_color(
    p_participant_code text,
    p_chart_color text
)
returns void
language plpgsql
security definer
set search_path = public
as $$
declare
    v_user_id uuid := auth.uid();
    v_color text := lower(trim(coalesce(p_chart_color, '')));
    v_code text := left(trim(coalesce(p_participant_code, '')), 80);
begin
    if v_user_id is null then
        raise exception 'not authenticated' using errcode = '42501';
    end if;
    if v_color !~ '^#[0-9a-f]{6}$' then
        raise exception 'invalid chart color' using errcode = '22023';
    end if;

    insert into public.participant_settings (user_id, participant_code, chart_color, updated_at)
    values (v_user_id, v_code, v_color, now())
    on conflict (user_id) do update
        set participant_code = excluded.participant_code,
            chart_color = excluded.chart_color,
            updated_at = now();
end;
$$;

revoke all on function public.save_participant_chart_color(text, text) from public;
revoke all on function public.save_participant_chart_color(text, text) from anon;
grant execute on function public.save_participant_chart_color(text, text) to authenticated;
