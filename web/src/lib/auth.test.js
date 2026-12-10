import { describe, expect, it } from 'vitest'
import { isValidEmail, isValidPassword, normalizeEmail, profileFromUser } from './auth.js'

describe('auth helpers', () => {
  it('normalizes and validates email', () => {
    expect(normalizeEmail('  User@Example.COM ')).toBe('user@example.com')
    expect(isValidEmail('user@example.com')).toBe(true)
    expect(isValidEmail('user@example')).toBe(false)
    expect(isValidEmail('')).toBe(false)
  })

  it('validates password', () => {
    expect(isValidPassword('12345')).toBe(false)
    expect(isValidPassword('123456')).toBe(true)
  })

  it('falls back to email when profile metadata is empty', () => {
    expect(profileFromUser({ email: 'user@example.com', user_metadata: {} })).toEqual({
      name: 'user',
      code: '',
      email: 'user@example.com',
      chartColor: '#2563eb'
    })
    expect(profileFromUser({ email: 'user@example.com', user_metadata: { display_name: 'Аня', participant_code: 'a1' } })).toEqual({
      name: 'Аня',
      code: 'a1',
      email: 'user@example.com',
      chartColor: '#2563eb'
    })
  })
})
