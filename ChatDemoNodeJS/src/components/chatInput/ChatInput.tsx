import clsx from 'clsx'
import { memo, useCallback, useEffect, useLayoutEffect, useRef } from 'react'
import {
  IconGlobeLanguageOutline14,
  IconPaperclipOutline16,
  IconPlayMediaOutline16,
  IconSendOutline16,
  IconStopFill16,
  IconThinkOutline14,
} from '../base/icons.js'
import { setSearch, setThinking, setAutoRead, useSettings } from '../../services/settings.js'
import { useIsMobile } from '../../app/viewport.js'
import { sendMessage, stopReply, useChatStore } from '../../services/chat/store.js'
import {
  addDraftFiles,
  EMPTY_DRAFT,
  getDraft,
  prepareDraftMessage,
  removeDraftAttachment,
  retryDraftAttachment,
  setDraftText,
  useDrafts,
} from '../../services/chat/drafts.js'
import { stopReadAloud, useReadAloud } from '../../services/speech/readAloud.js' // <-- ДОБАВЛЕН ИМПОРТ
import { IconButton } from '../base/IconButton.js'
import { Tooltip } from '../base/Tooltip.js'
import { ensureApiKey } from '../settings/settingsDialogState.js'
import { DragMask, useFileDrop } from './DragMask.js'
import { showToast } from '../base/toastState.js'
import { ACCEPT, useUploads } from '../../services/attachments.js'
import { DraftAttachments } from './DraftAttachments.js'
import { useVoiceInput } from './useVoiceInput.js'
import { VoiceButton } from './VoiceButton.js'
import { Spectrum } from './Spectrum.js'
import { useTranslate } from '../../i18n/index.js'
import styles from './ChatInput.module.css'

/** 输入框：自适应高度的文本框 + 文件 + 深度思考与智能搜索开关 + 语音输入 + 发送 / 停止 */
export const ChatInput = memo(function ChatInput({ sessionId }: { sessionId: string | null }) {
  return <Input key={sessionId === null ? 'new' : `session:${sessionId}`} sessionId={sessionId} />
})

const Input = ({ sessionId }: { sessionId: string | null }) => {
  const t = useTranslate()
  const draft = useDrafts((state) => state.drafts.get(sessionId) ?? EMPTY_DRAFT)
  const { text, attachments } = draft
  const setText = (value: string) => setDraftText(sessionId, value)
  const draftReady = useUploads((state) => prepareDraftMessage(draft, state.tasks) !== null)
  const streaming = useChatStore(
      (state) => sessionId !== null && Object.hasOwn(state.streaming, sessionId)
  )
  const thinking = useSettings((state) => state.thinking)
  const importingHistory = useChatStore((state) => state.importingHistory)
  const isMobile = useIsMobile()
  const search = useSettings((state) => state.search)
  const autoRead = useSettings((state) => state.autoRead)

  // === НОВЫЙ БЛОК: Отслеживаем статус озвучивания ===
  const readAloudStatus = useReadAloud((state) => state.status)
  const isPlayingAudio = readAloudStatus === 'playing' || readAloudStatus === 'loading'

  const fileInputRef = useRef<HTMLInputElement>(null)
  const textareaRef = useRef<HTMLTextAreaElement>(null)
  const togglesRef = useRef<HTMLDivElement>(null)

  useLayoutEffect(() => {
    const toggles = togglesRef.current
    if (!toggles) {
      return
    }

    const updateLabels = () => {
      toggles.classList.remove(styles.collapsedToggles)
      toggles.classList.toggle(styles.collapsedToggles, toggles.scrollWidth > toggles.clientWidth)
    }

    updateLabels()
    const observer = new ResizeObserver(updateLabels)
    observer.observe(toggles)
    return () => observer.disconnect()
  }, [t])

  const acceptFiles = (files: File[]) => {
    if (files.length === 0 || useChatStore.getState().importingHistory || !ensureApiKey()) {
      return
    }
    const error = addDraftFiles(sessionId, files, useSettings.getState().apiKey ?? '')
    if (error) {
      showToast(error)
    }
  }
  const retryFile = useCallback(
      (id: string) => {
        if (!useChatStore.getState().importingHistory && ensureApiKey()) {
          retryDraftAttachment(sessionId, id, useSettings.getState().apiKey ?? '')
        }
      },
      [sessionId]
  )
  const removeFile = useCallback(
      (id: string) => {
        if (!useChatStore.getState().importingHistory) {
          removeDraftAttachment(sessionId, id)
        }
      },
      [sessionId]
  )
  const dragging = useFileDrop(acceptFiles)

  const voice = useVoiceInput((transcript) => {
    const textarea = textareaRef.current
    const current = getDraft(sessionId).text
    const start = textarea?.selectionStart ?? current.length
    const end = textarea?.selectionEnd ?? current.length
    setText(current.slice(0, start) + transcript + current.slice(end))
    requestAnimationFrame(() => {
      textarea?.focus({ preventScroll: true })
      textarea?.setSelectionRange(start + transcript.length, start + transcript.length)
    })
  })

  const cancelVoice = voice.cancel
  useEffect(
      () =>
          useChatStore.subscribe((state, previous) => {
            if (state.importingHistory && !previous.importingHistory) {
              cancelVoice()
            }
          }),
      [cancelVoice]
  )

  const recording = voice.status === 'recording'
  const canSend = !importingHistory && !streaming && voice.status === 'idle' && draftReady

  const send = () => {
    if (
        useChatStore.getState().importingHistory ||
        voice.status !== 'idle' ||
        !prepareDraftMessage(getDraft(sessionId), useUploads.getState().tasks)
    ) {
      return
    }
    if (!ensureApiKey() || !sendMessage(sessionId)) {
      return
    }
    stopReadAloud()
    if (isMobile) {
      textareaRef.current?.blur()
    } else {
      textareaRef.current?.focus()
    }
  }

  return (
      <div
          className={clsx(styles.wrapper, sessionId === null ? styles.home : styles.session)}
          onClick={(event) => {
            if (event.target === event.currentTarget) {
              textareaRef.current?.focus({ preventScroll: true })
            }
          }}
      >
        <DraftAttachments items={attachments} onRetry={retryFile} onRemove={removeFile} />
        <div className={styles.textareaWrapper}>
        <textarea
            ref={textareaRef}
            className={clsx(styles.textarea, recording && isMobile && styles.textareaHidden)}
            placeholder={t('chatInputPlaceholderChat')}
            rows={2}
            autoFocus={!isMobile}
            disabled={importingHistory}
            value={text}
            onChange={(event) => setText(event.target.value)}
            onMouseDown={(event) => {
              if (isMobile && event.button === 0 && document.activeElement !== event.currentTarget) {
                event.preventDefault()
                event.currentTarget.focus({ preventScroll: true })
              }
            }}
            onKeyDown={(event) => {
              if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
                event.preventDefault()
                send()
              }
            }}
            onPaste={(event) => {
              const files = Array.from(event.clipboardData.files)
              if (files.length > 0) {
                event.preventDefault()
                acceptFiles(files)
              }
            }}
        />
          {recording && isMobile ? <Spectrum getAnalyser={voice.getAnalyser} /> : null}
          <div className={styles.mirror} aria-hidden>
            {`${text}\n`}
          </div>
        </div>
        <div className={styles.functionRow}>
          {/* 深度思考 / 智能搜索 / 自动朗读 开关 */}
          <div ref={togglesRef} className={styles.toggles}>
            <Tooltip content={t('deactivatedThinkTooltip')}>
              <button
                  type="button"
                  className={clsx(styles.toggle, thinking && styles.selected)}
                  aria-label={t('thinkingSwitch')}
                  aria-pressed={thinking}
                  onClick={() => setThinking(!thinking)}
              >
                <IconThinkOutline14 />
                <span className={styles.toggleLabel}>{t('thinkingSwitch')}</span>
              </button>
            </Tooltip>
            <Tooltip content={t('deactivatedSearchTooltip')}>
              <button
                  type="button"
                  className={clsx(styles.toggle, search && styles.selected)}
                  aria-label={t('search')}
                  aria-pressed={search}
                  onClick={() => setSearch(!search)}
              >
                <IconGlobeLanguageOutline14 />
                <span className={styles.toggleLabel}>{t('search')}</span>
              </button>
            </Tooltip>
            <Tooltip content={t('deactivatedAutoReadTooltip')}>
              <button
                  type="button"
                  className={clsx(styles.toggle, autoRead && styles.selected)}
                  aria-label={t('autoRead')}
                  aria-pressed={autoRead}
                  onClick={() => setAutoRead(!autoRead)}
              >
                <IconPlayMediaOutline16 />
                <span className={styles.toggleLabel}>{t('autoRead')}</span>
              </button>
            </Tooltip>

            {/* === НОВАЯ КНОПКА: Остановка озвучивания === */}
            {isPlayingAudio ? (
                <Tooltip content={t('stopReadAloud') || 'Остановить озвучивание'}>
                  <button
                      type="button"
                      className={clsx(styles.toggle, styles.selected)}
                      style={{ borderColor: 'var(--dsw-alias-state-error-primary)', color: 'var(--dsw-alias-state-error-primary)' }}
                      aria-label={t('stopReadAloud') || 'Остановить озвучивание'}
                      onClick={stopReadAloud}
                  >
                    <IconStopFill16 />
                    <span className={styles.toggleLabel}>{t('stop') || 'Стоп'}</span>
                  </button>
                </Tooltip>
            ) : null}
            {/* ================================================== */}

          </div>
          <div className={styles.right}>
            <VoiceButton
                status={voice.status}
                disabled={!voice.available}
                seconds={voice.seconds}
                onClick={() => {
                  if (
                      voice.status !== 'idle' ||
                      (!useChatStore.getState().importingHistory && ensureApiKey())
                  ) {
                    void voice.toggle()
                  }
                }}
            />
            <IconButton
                size="m"
                tone="primary"
                icon={<IconPaperclipOutline16 />}
                tooltip={t('uploadFile')}
                disabled={importingHistory}
                onClick={() => ensureApiKey() && fileInputRef.current?.click()}
            />
            <input
                ref={fileInputRef}
                type="file"
                multiple
                hidden
                accept={ACCEPT}
                onChange={(event) => {
                  acceptFiles(Array.from(event.target.files ?? []))
                  event.target.value = ''
                }}
            />
            {streaming && sessionId ? (
                <button
                    type="button"
                    className={styles.sendButton}
                    aria-label={t('chatInputStopButtonTooltip')}
                    onClick={() => {
                      stopReadAloud()
                      stopReply(sessionId)
                    }}
                >
                  <IconStopFill16 />
                </button>
            ) : (
                <button
                    type="button"
                    className={clsx(styles.sendButton, !canSend && styles.disabled)}
                    aria-label={t('send')}
                    aria-disabled={!canSend}
                    onClick={send}
                >
                  <IconSendOutline16 />
                </button>
            )}
          </div>
        </div>
        {dragging ? <DragMask /> : null}
      </div>
  )
}