import React, { useState } from 'react'
import { isValidEmail, submitBugReport, validateBugReportFiles } from './lib/bugReport.js'
import { BUG_REPORT_TEXTS as t } from './lib/bugReportTexts.js'

export default function BugReportDialog({ version, mode, settings, onClose }) {
  const [files, setFiles] = useState([])
  const [comment, setComment] = useState('')
  const [email, setEmail] = useState('')
  const [status, setStatus] = useState('')
  const [isError, setIsError] = useState(false)
  const [busy, setBusy] = useState(false)
  const [issueUrl, setIssueUrl] = useState('')

  const report = (text, error = false) => {
    setStatus(text)
    setIsError(error)
  }

  async function send(event) {
    event.preventDefault()
    const checked = validateBugReportFiles(files)
    if (!checked.ok) return report(checked.message, true)
    if (!comment.trim()) return report(t.needComment, true)
    if (!isValidEmail(email)) return report(t.invalidEmail, true)

    setBusy(true)
    setIssueUrl('')
    report(t.sending)
    try {
      const result = await submitBugReport({
        files: checked.files,
        comment,
        email,
        meta: { client: 'web', version, mode, settings }
      })
      let safeUrl = ''
      try {
        const parsed = new URL(result.issueUrl)
        if (parsed.protocol === 'https:' && parsed.hostname === 'github.com' &&
            parsed.pathname.startsWith('/RomanLyavin/online-challenges/')) {
          safeUrl = parsed.toString()
        }
      } catch { /* ignore */ }
      setIssueUrl(safeUrl)
      report(t.success)
    } catch (error) {
      report(error.message || t.error, true)
    } finally {
      setBusy(false)
    }
  }

  return (
    <div
      className="modal-backdrop"
      onMouseDown={(event) => {
        if (event.target === event.currentTarget && !busy) onClose()
      }}
    >
      <section className="modal-card" role="dialog" aria-modal="true" aria-labelledby="bug-report-title">
        <div className="modal-header">
          <h2 id="bug-report-title">{t.title}</h2>
          <button
            type="button"
            className="icon-button dark"
            onClick={onClose}
            disabled={busy}
            aria-label={t.close}
          >
            ✕
          </button>
        </div>
        <p className="muted">{t.hint}</p>
        <p className="muted">{t.publicNotice}</p>

        <form onSubmit={send}>
          <label className="field">
            {t.files}
            <input
              type="file"
              multiple
              accept=".png,.jpg,.jpeg,.webp,.txt,.log,.json"
              onChange={(event) => {
                setFiles(Array.from(event.target.files || []))
                setIssueUrl('')
              }}
            />
          </label>
          <p className="muted">
            {t.attachmentHint}
            {files.length ? ` · ${t.selected}: ${files.length}` : ''}
          </p>
          {files.length > 0 && (
            <ul className="bug-report-files">
              {files.map((file, index) => (
                <li key={`${file.name}-${file.size}-${file.lastModified}-${index}`}>{file.name}</li>
              ))}
            </ul>
          )}

          <label className="field">
            {t.comment}
            <textarea rows={4} value={comment} onChange={(event) => setComment(event.target.value)} />
          </label>
          <label className="field">
            {t.email}
            <input type="email" value={email} onChange={(event) => setEmail(event.target.value)} />
          </label>

          {status && <p className={isError ? 'error-text' : 'muted'}>{status}</p>}
          {issueUrl && (
            <p><a href={issueUrl} target="_blank" rel="noreferrer">{t.openIssue}</a></p>
          )}

          <div className="modal-actions">
            <button type="button" className="secondary-button" onClick={onClose} disabled={busy}>
              {t.close}
            </button>
            <button type="submit" className="primary-button" disabled={busy}>
              {t.send}
            </button>
          </div>
        </form>
      </section>
    </div>
  )
}
