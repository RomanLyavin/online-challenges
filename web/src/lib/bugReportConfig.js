// Публичный endpoint Supabase Edge Function (Cloudflare workers.dev недоступен в РФ).
// VITE_SUPABASE_URL задаётся при сборке; fallback — публичный URL проекта.
const SUPABASE_URL = (import.meta.env.VITE_SUPABASE_URL || 'https://feprenzycevqmjvgeicc.supabase.co')
  .trim()
  .replace(/\/$/, '')

export const SUPABASE_PUBLISHABLE_KEY = (
  import.meta.env.VITE_SUPABASE_PUBLISHABLE_KEY ||
  import.meta.env.VITE_SUPABASE_ANON_KEY ||
  ''
).trim()

export const BUG_REPORT_ENDPOINT = `${SUPABASE_URL}/functions/v1/bug-report`
