import { create } from 'zustand'
import type { TranslationMessage } from '../../i18n/index.js'
import { ApiError } from '../api/client.js'
import { classifyApiError } from '../api/errors.js'
import { synthesize, TTS_SAMPLE_RATE } from '../api/speech.js'
import { useSettings } from '../settings.js'

export type ReadAloudStatus = 'idle' | 'loading' | 'playing'

type ReadAloudState = {
  messageId: string | null
  status: ReadAloudStatus
}

export const useReadAloud = create<ReadAloudState>(() => ({ messageId: null, status: 'idle' }))

/** 首帧前多缓冲一点，减少网络抖动造成的断续 */
const START_DELAY = 0.1

let current: { controller: AbortController; context: AudioContext } | null = null

const finish = (controller: AbortController) => {
  if (current?.controller !== controller) {
    return
  }
  void current.context.close()
  current = null
  useReadAloud.setState({ messageId: null, status: 'idle' })
}

/** 停止当前朗读（发送、停止生成、切换会话等场景调用） */
export const stopReadAloud = () => {
  if (current) {
    const { controller } = current
    controller.abort()
    finish(controller)
  }
}

/** 16-bit 小端 PCM 转成 Float32；奇数字节留到下一段 */
const toFloat32 = (bytes: Uint8Array) => {
  const samples = new Float32Array(bytes.length >> 1)
  const view = new DataView(bytes.buffer, bytes.byteOffset, samples.length * 2)
  for (let i = 0; i < samples.length; i++) {
    samples[i] = view.getInt16(i * 2, true) / 0x8000
  }
  return samples
}

export const describeReadAloudError = (error: unknown): TranslationMessage | string => {
  if (error instanceof ApiError && error.kind === 'protocol') {
    return error.message
  }
  if (error instanceof ApiError && error.status === 400) {
    return { key: 'ttsUnavailable' }
  }
  switch (classifyApiError(error)) {
    case 'unauthorized':
      return { key: 'apiKeyInvalidRetry' }
    case 'insufficientBalance':
      return { key: 'insufficientBalance' }
    case 'rateLimited':
      return { key: 'rateLimited' }
    default:
      return { key: 'ttsFailed' }
  }
}

/** Очищает markdown-текст от кода, таблиц и лишних символов для корректной озвучки. */
export const extractPlainText = (markdown: string) => {
  return markdown
    .replace(/```[\s\S]*?```/g, '') // Удаляем блоки кода
    .replace(/^\|.*\|$/gm, '') // Удаляем строки таблиц
    .replace(/`[^`]*`/g, '') // Удаляем строчный код
    .replace(/\[citation:\d+\]/g, '') // Удаляем цитаты
    .replace(/(?:https?:\/\/|www\.)[^\s]+/g, '') // Удаляем голые ссылки
    .trim()
}

/**
 * Разбивает текст на предложения/фрагменты для последовательной отправки в TTS.
 * Группирует короткие предложения, чтобы избежать прерывистого звука.
 */
export const splitTextForTts = (text: string): string[] => {
  // Разбиваем по знакам препинания (включая китайские) и переносам строк
  const sentences = text.match(/[^.!?。！？\n]+[.!?。！？]?/g) || [text]
  const chunks: string[] = []
  let currentChunk = ''

  for (let s of sentences) {
    s = s.trim()
    if (!s) continue

    // Ограничиваем размер фрагмента примерно 300 символами
    if (currentChunk.length + s.length > 300) {
      if (currentChunk) chunks.push(currentChunk)
      currentChunk = s
    } else {
      currentChunk += (currentChunk ? ' ' : '') + s
    }
  }
  if (currentChunk) chunks.push(currentChunk)

  return chunks.length > 0 ? chunks : [text]
}

/**
 * Воспроизводит массив текстовых фрагментов последовательно.
 * Скачивает и ставит в очередь аудио-буферы, начиная воспроизведение сразу же,
 * как только пришел первый фрагмент.
 */
const playQueue = async (
  messageId: string,
  chunks: string[],
  controller: AbortController,
  context: AudioContext,
  onError: (error: unknown) => void
) => {
  let nextTime = 0
  let lastSource: AudioBufferSourceNode | null = null
  let rest = new Uint8Array(0)
  const { apiKey, ttsVoice } = useSettings.getState()

  try {
    // Некоторые браузеры требуют явного возобновления контекста после создания
    if (context.state === 'suspended') {
      await context.resume()
    }

    for (const text of chunks) {
      if (controller.signal.aborted) break

      const stream = await synthesize(apiKey ?? '', text, ttsVoice, controller.signal)
      const reader = stream.getReader()

      const onAbort = () => void reader.cancel().catch(() => {})
      controller.signal.addEventListener('abort', onAbort)

      try {
        for (;;) {
          const { done, value } = await reader.read()
          if (done) break

          const bytes = new Uint8Array(rest.length + value.length)
          bytes.set(rest)
          bytes.set(value, rest.length)
          const samples = toFloat32(bytes)
          rest = bytes.slice(samples.length * 2)

          if (samples.length === 0) continue

          const buffer = context.createBuffer(1, samples.length, TTS_SAMPLE_RATE)
          buffer.copyToChannel(samples, 0)
          const source = context.createBufferSource()
          source.buffer = buffer
          source.connect(context.destination)

          nextTime = Math.max(nextTime, context.currentTime + (lastSource ? 0 : START_DELAY))
          source.start(nextTime)
          nextTime += buffer.duration
          lastSource = source

          if (useReadAloud.getState().status === 'loading') {
            useReadAloud.setState({ status: 'playing' })
          }
        }
      } finally {
        controller.signal.removeEventListener('abort', onAbort)
      }
    }

    if (lastSource) {
      lastSource.onended = () => finish(controller)
    } else {
      finish(controller)
    }
  } catch (error) {
    if (!controller.signal.aborted) {
      finish(controller)
      onError(error)
    }
  }
}

/** Запуск озвучки по клику на кнопку. Автоматически разбивает длинный текст. */
export const toggleReadAloud = (
  messageId: string,
  text: string,
  onError: (error: unknown) => void
) => {
  const reading = useReadAloud.getState().messageId
  stopReadAloud()
  if (reading === messageId) {
    return
  }

  const controller = new AbortController()
  // Создаем AudioContext синхронно в рамках пользовательского жеста
  const context = new AudioContext({ sampleRate: TTS_SAMPLE_RATE })
  current = { controller, context }
  useReadAloud.setState({ messageId, status: 'loading' })

  const chunks = splitTextForTts(text)
  void playQueue(messageId, chunks, controller, context, onError)
}

/** Запуск фоновой озвучки после завершения генерации ответа */
export const startAutoRead = (
  messageId: string,
  text: string,
  onError: (error: unknown) => void
) => {
  const reading = useReadAloud.getState().messageId
  if (reading === messageId) return // Уже читаем это сообщение
  stopReadAloud()

  const controller = new AbortController()
  const context = new AudioContext({ sampleRate: TTS_SAMPLE_RATE })
  current = { controller, context }
  useReadAloud.setState({ messageId, status: 'loading' })

  const chunks = splitTextForTts(text)
  void playQueue(messageId, chunks, controller, context, onError)
}