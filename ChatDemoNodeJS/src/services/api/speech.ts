import { ApiError, request } from './client.js'
import { useSettings } from '../settings.js'

/**
 * 语音接口：
 * - ASR：POST /v1/tools/asr，multipart 上传 WAV / Ogg Opus，一次返回全文
 * - TTS：POST /v1/tools/tts，返回音频字节流（产出首帧后即返回 200）
 * 鉴权都用 Authorization: Bearer。地址每次请求时从设置读取。
 */
export type TtsVoice = 'stella' | 'tide'

/** TTS 输出的裸 PCM 参数：24kHz、单声道、16-bit 小端 */
export const TTS_SAMPLE_RATE = 24000

/** 语音识别：audio 为 WAV（单声道 16-bit PCM）或 Ogg Opus，时长不超过 120 秒、大小不超过 8 MiB */
export const transcribe = async (
  apiKey: string,
  audio: Blob,
  signal?: AbortSignal
): Promise<string> => {
  // ASR по-прежнему использует основной API (если он там есть)
  const apiOrigin = useSettings.getState().apiOrigin
  const form = new FormData()
  form.append('file', audio, 'recording.wav')

  const response = await request(`${apiOrigin}/v1/tools/asr`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${apiKey}` },
    body: form,
    signal,
  })

  const raw = await response.text()
  let body: unknown
  try {
    body = JSON.parse(raw)
  } catch {
    throw new ApiError('protocol', raw)
  }
  if (
    typeof body !== 'object' ||
    body === null ||
    !('text' in body) ||
    typeof body.text !== 'string'
  ) {
    throw new ApiError('protocol', raw)
  }
  return body.text
}

/**
 * 语音合成：返回裸 PCM 字节流；服务端默认过滤代码块、表格、引用标记与长公式
 */
export const synthesize = async (
  apiKey: string,
  text: string,
  voice: TtsVoice,
  signal: AbortSignal
): Promise<ReadableStream<Uint8Array>> => {
  // Берем адрес TTS из настроек, если не задан — падаем на основной API
  const settings = useSettings.getState()
  const ttsOrigin = settings.ttsOrigin || settings.apiOrigin

  // Формируем URL к нашему Java-серверу (Проект 3)
  const url = `${ttsOrigin}/v1/tools/tts`

  let response: Response
  try {
    // Используем нативный fetch, так как модуль request в client.ts жестко привязан к getApiOrigin()
    response = await fetch(url, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        // Отправляем ключ, если он есть (для нашего Java-сервера он не обязателен, но не помешает)
        ...(apiKey ? { Authorization: `Bearer ${apiKey}` } : {}),
      },
      body: JSON.stringify({
        text,
        voice_id: voice,
        format: 'pcm',
        filter_markdown: true
      }),
      signal,
    })
  } catch (error) {
    if (signal.aborted) throw error
    throw new ApiError('network', error instanceof Error ? error.message : String(error))
  }

  if (!response.ok) {
    const errText = await response.text().catch(() => '')
    let message = errText
    try {
      // Пытаемся распарсить ошибку в формате нашего Java-сервера (Проект 3)
      const parsed = JSON.parse(errText)
      if (parsed.message) message = parsed.message
      else if (parsed.error?.message) message = parsed.error.message
    } catch {
      // Если не JSON, оставляем как есть
    }
    throw new ApiError('http', message || 'TTS generation failed', response.status)
  }

  if (!response.body) {
    throw new ApiError('protocol', 'No response body from TTS service')
  }

  return response.body
}