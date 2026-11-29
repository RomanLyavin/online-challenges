import { describe, expect, it } from 'vitest'
import { BUG_REPORT_ENDPOINT } from './bugReportConfig.js'
import {
  MAX_BUG_REPORT_BYTES,
  buildBugReportForm,
  fileExtension,
  isValidEmail,
  submitBugReport,
  validateBugReportFiles
} from './bugReport.js'
import { BUG_REPORT_TEXTS as t } from './bugReportTexts.js'

const files = [
  { name: 'screen.png', size: 1024 },
  { name: 'steps.log', size: 2048 }
]

describe('bug report texts', () => {
  it('reproduces the exact TrackFix labels', () => {
    expect(t.button).toBe('\u043f\u043e\u0434\u0435\u043b\u0438\u0442\u044c\u0441\u044f \u0431\u0430\u0433\u043e\u043c')
    expect(t.hint).toBe(
      '\u0443\u043a\u0430\u0436\u0438\u0442\u0435 \u043f\u0440\u0438\u043c\u0435\u0440\u044b \u0444\u0430\u0439\u043b\u043e\u0432 \u0441 \u043e\u0448\u0438\u0431\u043a\u043e\u0439, ' +
      '\u0434\u043e\u0431\u0430\u0432\u044c\u0442\u0435 \u043f\u043e\u0434\u0440\u043e\u0431\u043d\u043e\u0441\u0442\u0438 - ' +
      '\u043a\u0430\u043a\u043e\u0439 \u0440\u0435\u0436\u0438\u043c \u0438\u0441\u043f\u043e\u043b\u044c\u0437\u043e\u0432\u0430\u043b\u0438, ' +
      '\u043a\u0430\u043a\u0438\u0435 \u0433\u0430\u043b\u043e\u0447\u043a\u0438'
    )
    expect(t.send).toBe('\u043e\u0442\u043f\u0440\u0430\u0432\u0438\u0442\u044c')
    expect(t.publicNotice).toMatch(/публичными/)
  })

  it('uses a public HTTPS endpoint', () => {
    expect(BUG_REPORT_ENDPOINT).toMatch(/^https:\/\//)
  })
})

describe('bug report validation', () => {
  it('accepts screenshots and logs', () => {
    expect(validateBugReportFiles(files)).toEqual({ ok: true, files })
    expect(fileExtension('SHOT.JPEG')).toBe('jpeg')
  })

  it('accepts exactly the size limit and rejects one byte more', () => {
    expect(validateBugReportFiles([{ name: 'big.log', size: MAX_BUG_REPORT_BYTES }]).ok).toBe(true)
    expect(validateBugReportFiles([{ name: 'big.log', size: MAX_BUG_REPORT_BYTES + 1 }]).message)
      .toBe(t.tooLarge)
  })

  it('rejects missing files and unsupported extensions', () => {
    expect(validateBugReportFiles([]).message).toBe(t.needFiles)
    expect(validateBugReportFiles([{ name: 'track.gpx', size: 10 }]).message).toBe(t.wrongExtension)
  })

  it('validates the reply email', () => {
    expect(isValidEmail(' runner@example.com ')).toBe(true)
    expect(isValidEmail('runner.example.com')).toBe(false)
    expect(isValidEmail('')).toBe(false)
  })
})

describe('bug report submit', () => {
  it('builds the multipart fields expected by the Worker', () => {
    const form = buildBugReportForm({
      files: [new File([new Uint8Array([1])], 'screen.png')],
      comment: '  Шаги не посчитались  ',
      email: ' runner@example.com ',
      meta: { client: 'web', version: '1.6.7', mode: 'about', settings: { theme: 'dark' } }
    })
    const entries = Array.from(form.entries())
    expect(entries.find(([key]) => key === 'comment')[1]).toBe('Шаги не посчитались')
    expect(entries.find(([key]) => key === 'email')[1]).toBe('runner@example.com')
    expect(entries.find(([key]) => key === 'version')[1]).toBe('1.6.7')
    expect(entries.find(([key]) => key === 'settings')[1]).toBe('{"theme":"dark"}')
    expect(entries.filter(([key]) => key === 'files')).toHaveLength(1)
  })

  it('returns the issue URL on success and surfaces Worker errors', async () => {
    const originalFetch = globalThis.fetch
    let request = null
    globalThis.fetch = async (url, init) => {
      request = { url, init }
      return new Response(JSON.stringify({
        ok: true,
        issueNumber: 7,
        issueUrl: 'https://github.com/RomanLyavin/online-challenges/issues/7'
      }), { status: 201 })
    }
    try {
      const result = await submitBugReport({
        files: [new File([new Uint8Array([1])], 'screen.png')],
        comment: 'Ошибка',
        email: 'user@example.com',
        meta: { version: '1.6.7' }
      })
      expect(result.issueNumber).toBe(7)
      expect(request.url).toBe(BUG_REPORT_ENDPOINT)
      expect(request.init.method).toBe('POST')

      globalThis.fetch = async () => new Response(
        JSON.stringify({ ok: false, error: 'Attachments exceed 10 MB' }),
        { status: 413 }
      )
      await expect(submitBugReport({
        files: [],
        comment: 'Ошибка',
        email: 'user@example.com',
        meta: {}
      })).rejects.toThrow('Attachments exceed 10 MB')
    } finally {
      globalThis.fetch = originalFetch
    }
  })
})
