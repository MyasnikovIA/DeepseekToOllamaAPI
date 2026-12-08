import { useState } from 'react'
import { IconEditOutline16 } from '../base/icons.js'
import {
  normalizeApiOrigin,
  setApiOrigin,
  setAsrOrigin,
  setTtsOrigin,
  useSettings,
} from '../../services/settings.js'
import { useIsMobile } from '../../app/viewport.js'
import { IconButton } from '../base/IconButton.js'
import { useApiKeyForm } from './useApiKeyForm.js'
import { useTranslate } from '../../i18n/index.js'
import styles from './Settings.module.css'

/** API Key 的编辑状态：输入框与移动端底部的「确定」按钮共用 */
export const useApiKeyEditor = () => {
  const apiKey = useSettings((state) => state.apiKey)
  const [editing, setEditing] = useState(false)
  const form = useApiKeyForm(() => setEditing(false))
  return { apiKey, editing, setEditing, form, showInput: !apiKey || editing }
}

type ApiKeyEditor = ReturnType<typeof useApiKeyEditor>

/** API Key：保存后只显示掩码，点编辑按钮才能重新输入 */
export const ApiKeyField = ({ editor }: { editor: ApiKeyEditor }) => {
  const t = useTranslate()
  const isMobile = useIsMobile()
  const { apiKey, editing, setEditing, form, showInput } = editor

  return (
    <div className={styles.cell}>
      <div className={styles.apiKey}>
        <div className={styles.label}>{t('apiKeyStart')}</div>
        {apiKey && !editing ? (
          <div className={styles.apiKeySaved}>
            <span className={styles.apiKeyMask}>{'*'.repeat(apiKey.length)}</span>
            <IconButton
              tone="primary"
              icon={<IconEditOutline16 />}
              tooltip={t('apiKeyEdit')}
              onClick={() => setEditing(true)}
            />
          </div>
        ) : (
          <div className={styles.apiKeyInput}>
            <input
              type="password"
              placeholder={t('apiKeyPlaceholder')}
              autoComplete="off"
              spellCheck={false}
              autoFocus={!isMobile || editing}
              value={form.value}
              onChange={(event) => form.setValue(event.target.value)}
              onKeyDown={(event) => {
                if (event.key === 'Enter' && !event.nativeEvent.isComposing) {
                  void form.submit()
                }
              }}
              onBlur={() => {
                if (apiKey && !form.value.trim()) {
                  setEditing(false)
                }
              }}
            />
            {!isMobile && form.value.trim() ? (
              <>
                <span className={styles.divider} />
                <button
                  type="button"
                  className={styles.confirm}
                  disabled={form.verifying}
                  onMouseDown={(event) => event.preventDefault()}
                  onClick={() => void form.submit()}
                >
                  {form.verifying ? t('apiKeyVerifying') : t('confirm')}
                </button>
              </>
            ) : null}
          </div>
        )}
        {showInput && form.error ? <div className={styles.error}>{form.error}</div> : null}
      </div>
    </div>
  )
}

export const ApiKeyConfirm = ({ editor: { showInput, form } }: { editor: ApiKeyEditor }) => {
  const t = useTranslate()
  return showInput && form.value.trim() ? (
    <button
      type="button"
      className={styles.mobileConfirm}
      disabled={form.verifying}
      onMouseDown={(event) => event.preventDefault()}
      onClick={() => void form.submit()}
    >
      {form.verifying ? t('apiKeyVerifying') : t('confirm')}
    </button>
  ) : null
}

// ---------------------------------------------------------------------------
// API 地址（apiOrigin）
// ---------------------------------------------------------------------------

const useApiOriginForm = () => {
  const t = useTranslate()
  const saved = useSettings((state) => state.apiOrigin)
  const [value, setValue] = useState(saved)
  const [error, setError] = useState<string | null>(null)

  const submit = (onSaved?: () => void) => {
    const trimmed = value.trim()
    if (!trimmed) {
      setError(t('apiOriginInvalid'))
      return false
    }
    if (!setApiOrigin(trimmed)) {
      setError(t('apiOriginInvalid'))
      return false
    }
    setError(null)
    onSaved?.()
    return true
  }

  return { value, setValue, error, submit, saved }
}

export const useApiOriginEditor = () => {
  const [editing, setEditing] = useState(false)
  const form = useApiOriginForm()
  const saved = useSettings((state) => state.apiOrigin)
  return { form, saved, editing, setEditing, showInput: editing }
}

type ApiOriginEditor = ReturnType<typeof useApiOriginEditor>

export const ApiOriginField = ({ editor }: { editor: ApiOriginEditor }) => {
  const t = useTranslate()
  const isMobile = useIsMobile()
  const { form, saved, editing, setEditing, showInput } = editor

  const finish = () => {
    if (form.submit(() => setEditing(false))) {
      return
    }
  }

  return (
    <div className={styles.cell}>
      <div className={styles.apiKey}>
        <div className={styles.label}>{t('apiOriginLabel')}</div>
        {!editing ? (
          <div className={styles.apiKeySaved}>
            <span className={styles.apiOriginValue} title={saved}>
              {saved}
            </span>
            <IconButton
              tone="primary"
              icon={<IconEditOutline16 />}
              tooltip={t('apiOriginEdit')}
              onClick={() => {
                form.setValue(saved)
                setEditing(true)
              }}
            />
          </div>
        ) : (
          <div className={styles.apiKeyInput}>
            <input
              type="url"
              placeholder={t('apiOriginPlaceholder')}
              autoComplete="off"
              spellCheck={false}
              autoFocus={!isMobile}
              value={form.value}
              onChange={(event) => form.setValue(event.target.value)}
              onKeyDown={(event) => {
                if (event.key === 'Enter' && !event.nativeEvent.isComposing) {
                  finish()
                } else if (event.key === 'Escape') {
                  setEditing(false)
                }
              }}
              onBlur={() => {
                if (form.value.trim() === saved) {
                  setEditing(false)
                }
              }}
            />
            {!isMobile && form.value.trim() ? (
              <>
                <span className={styles.divider} />
                <button
                  type="button"
                  className={styles.confirm}
                  onMouseDown={(event) => event.preventDefault()}
                  onClick={finish}
                >
                  {t('confirm')}
                </button>
              </>
            ) : null}
          </div>
        )}
        {showInput && form.error ? <div className={styles.error}>{form.error}</div> : null}
      </div>
    </div>
  )
}

export const ApiOriginConfirm = ({ editor }: { editor: ApiOriginEditor }) => {
  const t = useTranslate()
  const { form, editing, setEditing } = editor
  if (!editing || !form.value.trim()) {
    return null
  }
  return (
    <button
      type="button"
      className={styles.mobileConfirm}
      onMouseDown={(event) => event.preventDefault()}
      onClick={() => {
        if (form.submit(() => setEditing(false))) {
          return
        }
      }}
    >
      {t('confirm')}
    </button>
  )
}

// ---------------------------------------------------------------------------
// TTS 语音服务地址（ttsOrigin）
// ---------------------------------------------------------------------------

const useTtsOriginForm = () => {
  const t = useTranslate()
  const saved = useSettings((state) => state.ttsOrigin)
  const [value, setValue] = useState(saved)
  const [error, setError] = useState<string | null>(null)

  const submit = (onSaved?: () => void) => {
    const trimmed = value.trim()
    if (!trimmed) {
      setError(t('ttsOriginInvalid'))
      return false
    }
    if (!setTtsOrigin(trimmed)) {
      setError(t('ttsOriginInvalid'))
      return false
    }
    setError(null)
    onSaved?.()
    return true
  }

  return { value, setValue, error, submit, saved }
}

export const useTtsOriginEditor = () => {
  const [editing, setEditing] = useState(false)
  const form = useTtsOriginForm()
  const saved = useSettings((state) => state.ttsOrigin)
  return { form, saved, editing, setEditing, showInput: editing }
}

type TtsOriginEditor = ReturnType<typeof useTtsOriginEditor>

export const TtsOriginField = ({ editor }: { editor: TtsOriginEditor }) => {
  const t = useTranslate()
  const isMobile = useIsMobile()
  const { form, saved, editing, setEditing, showInput } = editor

  const finish = () => {
    if (form.submit(() => setEditing(false))) {
      return
    }
  }

  return (
    <div className={styles.cell}>
      <div className={styles.apiKey}>
        <div className={styles.label}>{t('ttsOriginLabel')}</div>
        {!editing ? (
          <div className={styles.apiKeySaved}>
            <span className={styles.apiOriginValue} title={saved}>
              {saved}
            </span>
            <IconButton
              tone="primary"
              icon={<IconEditOutline16 />}
              tooltip={t('ttsOriginEdit')}
              onClick={() => {
                form.setValue(saved)
                setEditing(true)
              }}
            />
          </div>
        ) : (
          <div className={styles.apiKeyInput}>
            <input
              type="url"
              placeholder={t('ttsOriginPlaceholder')}
              autoComplete="off"
              spellCheck={false}
              autoFocus={!isMobile}
              value={form.value}
              onChange={(event) => form.setValue(event.target.value)}
              onKeyDown={(event) => {
                if (event.key === 'Enter' && !event.nativeEvent.isComposing) {
                  finish()
                } else if (event.key === 'Escape') {
                  setEditing(false)
                }
              }}
              onBlur={() => {
                if (form.value.trim() === saved) {
                  setEditing(false)
                }
              }}
            />
            {!isMobile && form.value.trim() ? (
              <>
                <span className={styles.divider} />
                <button
                  type="button"
                  className={styles.confirm}
                  onMouseDown={(event) => event.preventDefault()}
                  onClick={finish}
                >
                  {t('confirm')}
                </button>
              </>
            ) : null}
          </div>
        )}
        {showInput && form.error ? <div className={styles.error}>{form.error}</div> : null}
      </div>
    </div>
  )
}

export const TtsOriginConfirm = ({ editor }: { editor: TtsOriginEditor }) => {
  const t = useTranslate()
  const { form, editing, setEditing } = editor
  if (!editing || !form.value.trim()) {
    return null
  }
  return (
    <button
      type="button"
      className={styles.mobileConfirm}
      onMouseDown={(event) => event.preventDefault()}
      onClick={() => {
        if (form.submit(() => setEditing(false))) {
          return
        }
      }}
    >
      {t('confirm')}
    </button>
  )
}

// ---------------------------------------------------------------------------
// ASR 语音识别服务地址（asrOrigin）— используется "Voice input"
// ---------------------------------------------------------------------------

const useAsrOriginForm = () => {
  const t = useTranslate()
  const saved = useSettings((state) => state.asrOrigin)
  const [value, setValue] = useState(saved)
  const [error, setError] = useState<string | null>(null)

  const submit = (onSaved?: () => void) => {
    const trimmed = value.trim()
    if (!trimmed) {
      setError(t('asrOriginInvalid'))
      return false
    }
    if (!setAsrOrigin(trimmed)) {
      setError(t('asrOriginInvalid'))
      return false
    }
    setError(null)
    onSaved?.()
    return true
  }

  return { value, setValue, error, submit, saved }
}

export const useAsrOriginEditor = () => {
  const [editing, setEditing] = useState(false)
  const form = useAsrOriginForm()
  const saved = useSettings((state) => state.asrOrigin)
  return { form, saved, editing, setEditing, showInput: editing }
}

type AsrOriginEditor = ReturnType<typeof useAsrOriginEditor>

/** ASR 语音识别服务地址：默认隐藏，点编辑按钮显示输入框；已保存时用纯文本展示。 */
export const AsrOriginField = ({ editor }: { editor: AsrOriginEditor }) => {
  const t = useTranslate()
  const isMobile = useIsMobile()
  const { form, saved, editing, setEditing, showInput } = editor

  const finish = () => {
    if (form.submit(() => setEditing(false))) {
      return
    }
  }

  return (
    <div className={styles.cell}>
      <div className={styles.apiKey}>
        <div className={styles.label}>{t('asrOriginLabel')}</div>
        {!editing ? (
          <div className={styles.apiKeySaved}>
            <span className={styles.apiOriginValue} title={saved}>
              {saved}
            </span>
            <IconButton
              tone="primary"
              icon={<IconEditOutline16 />}
              tooltip={t('asrOriginEdit')}
              onClick={() => {
                form.setValue(saved)
                setEditing(true)
              }}
            />
          </div>
        ) : (
          <div className={styles.apiKeyInput}>
            <input
              type="url"
              placeholder={t('asrOriginPlaceholder')}
              autoComplete="off"
              spellCheck={false}
              autoFocus={!isMobile}
              value={form.value}
              onChange={(event) => form.setValue(event.target.value)}
              onKeyDown={(event) => {
                if (event.key === 'Enter' && !event.nativeEvent.isComposing) {
                  finish()
                } else if (event.key === 'Escape') {
                  setEditing(false)
                }
              }}
              onBlur={() => {
                if (form.value.trim() === saved) {
                  setEditing(false)
                }
              }}
            />
            {!isMobile && form.value.trim() ? (
              <>
                <span className={styles.divider} />
                <button
                  type="button"
                  className={styles.confirm}
                  onMouseDown={(event) => event.preventDefault()}
                  onClick={finish}
                >
                  {t('confirm')}
                </button>
              </>
            ) : null}
          </div>
        )}
        {showInput && form.error ? <div className={styles.error}>{form.error}</div> : null}
      </div>
    </div>
  )
}

/** 移动端：编辑 ASR 地址时在选项下方显示整行「确定」。 */
export const AsrOriginConfirm = ({ editor }: { editor: AsrOriginEditor }) => {
  const t = useTranslate()
  const { form, editing, setEditing } = editor
  if (!editing || !form.value.trim()) {
    return null
  }
  return (
    <button
      type="button"
      className={styles.mobileConfirm}
      onMouseDown={(event) => event.preventDefault()}
      onClick={() => {
        if (form.submit(() => setEditing(false))) {
          return
        }
      }}
    >
      {t('confirm')}
    </button>
  )
}