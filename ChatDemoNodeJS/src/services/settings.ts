import { create } from 'zustand'
import type { TtsVoice } from './api/speech.js'
import { normalizeLocation, type UserLocation } from './location.js'

export type Locale = 'zh-CN' | 'en-US'

/** 主题偏好；默认跟随系统 */
export type ThemePreference = 'light' | 'dark' | 'system'

/** 本机设置，存 localStorage：API Key、API 地址、语音识别地址、语音合成地址、语言、主题、位置、朗读音色、深度思考与智能搜索开关、侧边栏收起状态、系统提示词、温度 */
type Settings = {
  apiKey: string | null
  apiOrigin: string
  ttsOrigin: string
  /** Voice input (ASR) service URL */
  asrOrigin: string
  locale: Locale
  themePreference: ThemePreference
  location: UserLocation | null
  ttsVoice: TtsVoice
  thinking: boolean
  search: boolean
  autoRead: boolean
  siderCollapsed: boolean
  /** 选中的麦克风设备 ID，null 表示系统默认 */
  audioDeviceId: string | null
  // === LLM defaults, seeded from /api/config/public on first launch ===
  systemPrompt: string
  temperature: number
}

const KEYS = {
  apiKey: 'chat-demo:api-key',
  apiOrigin: 'chat-demo:api-origin',
  ttsOrigin: 'chat-demo:tts-origin',
  asrOrigin: 'chat-demo:asr-origin',
  locale: 'chat-demo:locale',
  location: 'chat-demo:location',
  themePreference: 'chat-demo:theme-preference',
  ttsVoice: 'chat-demo:tts-voice',
  thinking: 'chat-demo:thinking',
  search: 'chat-demo:search',
  autoRead: 'chat-demo:auto-read',
  siderCollapsed: 'chat-demo:sider-collapsed',
  audioDeviceId: 'chat-demo:audio-device-id',
  systemPrompt: 'chat-demo:system-prompt',
  temperature: 'chat-demo:temperature',
} as const

export const DEFAULT_SYSTEM_PROMPT = '该助手为DeepSeek，由深度求索公司创造。'
export const DEFAULT_TEMPERATURE = 0.7

const read = (key: string) => {
  try {
    return localStorage.getItem(key)
  } catch {
    return null
  }
}

const write = (key: string, value: string | null) => {
  try {
    if (value === null) {
      localStorage.removeItem(key)
    } else {
      localStorage.setItem(key, value)
    }
  } catch {
    // 存储不可用时只在内存中生效
  }
}

/** 规范化 API 地址：补 https、只接受 HTTP/HTTPS、去掉末尾斜杠与查询参数。 */
export const normalizeApiOrigin = (value: unknown): string | null => {
  if (typeof value !== 'string') {
    return null
  }
  const trimmed = value.trim()
  if (!trimmed) {
    return null
  }
  const candidate = /^[a-zA-Z][a-zA-Z\d+.-]*:\/\//.test(trimmed)
      ? trimmed
      : `https://${trimmed}`
  try {
    const url = new URL(candidate)
    if (url.protocol !== 'http:' && url.protocol !== 'https:') {
      return null
    }
    url.search = ''
    url.hash = ''
    const pathname = url.pathname.replace(/\/+$/, '')
    return `${url.origin}${pathname === '/' ? '' : pathname}`
  } catch {
    return null
  }
}

export const isChineseBrowser = (): boolean =>
    (typeof navigator === 'undefined' ? 'zh' : navigator.language).toLowerCase().startsWith('zh')

const initialApiOrigin = (): string =>
    normalizeApiOrigin(read(KEYS.apiOrigin)) ??
    normalizeApiOrigin(__API_ORIGIN__) ??
    __API_ORIGIN__

const initialTtsOrigin = (): string => {
  const saved = read(KEYS.ttsOrigin)
  if (saved) {
    const normalized = normalizeApiOrigin(saved)
    if (normalized) return normalized
  }
  return initialApiOrigin()
}

/** ASR по умолчанию идёт на тот же адрес, что и основной API. */
const initialAsrOrigin = (): string => {
  const saved = read(KEYS.asrOrigin)
  if (saved) {
    const normalized = normalizeApiOrigin(saved)
    if (normalized) return normalized
  }
  return initialApiOrigin()
}

const initialLocale = (): Locale => {
  const saved = read(KEYS.locale)
  if (saved === 'zh-CN' || saved === 'en-US') {
    return saved
  }
  return isChineseBrowser() ? 'zh-CN' : 'en-US'
}

const initialLocation = (): UserLocation | null => {
  try {
    const location = normalizeLocation(JSON.parse(read(KEYS.location) ?? 'null'))
    if (!location) {
      return null
    }
    return isChineseBrowser()
        ? location.region === 'CN' && location.province
            ? location
            : null
        : { region: location.region }
  } catch {
    return null
  }
}

const initialThemePreference = (): ThemePreference => {
  const saved = read(KEYS.themePreference)
  return saved === 'light' || saved === 'dark' ? saved : 'system'
}

const initialTtsVoice = (): TtsVoice => (read(KEYS.ttsVoice) === 'tide' ? 'tide' : 'stella')

const initialSystemPrompt = (): string => read(KEYS.systemPrompt) ?? DEFAULT_SYSTEM_PROMPT

const initialTemperature = (): number => {
  const saved = read(KEYS.temperature)
  if (saved == null) return DEFAULT_TEMPERATURE
  const n = Number(saved)
  if (!Number.isFinite(n) || n < 0 || n > 2) return DEFAULT_TEMPERATURE
  return n
}

export const useSettings = create<Settings>(() => ({
  apiKey: read(KEYS.apiKey) || 'local-dev',
  apiOrigin: initialApiOrigin(),
  ttsOrigin: initialTtsOrigin(),
  asrOrigin: initialAsrOrigin(),
  locale: initialLocale(),
  location: initialLocation(),
  themePreference: initialThemePreference(),
  ttsVoice: initialTtsVoice(),
  thinking: read(KEYS.thinking) === 'true',
  search: read(KEYS.search) === 'true',
  autoRead: read(KEYS.autoRead) === 'true',
  siderCollapsed: read(KEYS.siderCollapsed) === 'true',
  audioDeviceId: read(KEYS.audioDeviceId) || null,
  systemPrompt: initialSystemPrompt(),
  temperature: initialTemperature(),
}))

export const setLocale = (locale: Locale) => {
  write(KEYS.locale, locale)
  useSettings.setState({ locale })
}

export const setLocation = (value: UserLocation | null) => {
  const location = normalizeLocation(value)
  write(KEYS.location, location ? JSON.stringify(location) : null)
  useSettings.setState({ location })
}

export const setThemePreference = (themePreference: ThemePreference) => {
  write(KEYS.themePreference, themePreference)
  useSettings.setState({ themePreference })
}

export const setTtsVoice = (ttsVoice: TtsVoice) => {
  write(KEYS.ttsVoice, ttsVoice)
  useSettings.setState({ ttsVoice })
}

export const setApiKey = (apiKey: string | null) => {
  write(KEYS.apiKey, apiKey)
  useSettings.setState({ apiKey })
}

export const setApiOrigin = (value: string): boolean => {
  const apiOrigin = normalizeApiOrigin(value)
  if (!apiOrigin) {
    return false
  }
  write(KEYS.apiOrigin, apiOrigin)
  useSettings.setState({ apiOrigin })
  return true
}

export const setTtsOrigin = (value: string): boolean => {
  const ttsOrigin = normalizeApiOrigin(value)
  if (!ttsOrigin) {
    return false
  }
  write(KEYS.ttsOrigin, ttsOrigin)
  useSettings.setState({ ttsOrigin })
  return true
}

/** Сохранить адрес сервиса распознавания речи (ASR). */
export const setAsrOrigin = (value: string): boolean => {
  const asrOrigin = normalizeApiOrigin(value)
  if (!asrOrigin) {
    return false
  }
  write(KEYS.asrOrigin, asrOrigin)
  useSettings.setState({ asrOrigin })
  return true
}

export const setThinking = (thinking: boolean) => {
  write(KEYS.thinking, String(thinking))
  useSettings.setState({ thinking })
}

export const setSearch = (search: boolean) => {
  write(KEYS.search, String(search))
  useSettings.setState({ search })
}

export const setAutoRead = (autoRead: boolean) => {
  write(KEYS.autoRead, String(autoRead))
  useSettings.setState({ autoRead })
}

export const setSiderCollapsed = (siderCollapsed: boolean) => {
  write(KEYS.siderCollapsed, String(siderCollapsed))
  useSettings.setState({ siderCollapsed })
}

/** Сохранить выбранный микрофон (deviceId из enumerateDevices) */
export const setAudioDeviceId = (audioDeviceId: string | null) => {
  write(KEYS.audioDeviceId, audioDeviceId)
  useSettings.setState({ audioDeviceId })
}

export const saveSystemPrompt = (systemPrompt: string) => {
  write(KEYS.systemPrompt, systemPrompt)
  useSettings.setState({ systemPrompt })
}

export const saveTemperature = (temperature: number) => {
  const normalized =
      Number.isFinite(temperature) && temperature >= 0 && temperature <= 2
          ? temperature
          : DEFAULT_TEMPERATURE
  write(KEYS.temperature, String(normalized))
  useSettings.setState({ temperature: normalized })
}

export const fetchPublicConfig = async (): Promise<void> => {
  const { apiOrigin, apiKey } = useSettings.getState()
  try {
    const resp = await fetch(`${apiOrigin}/api/config/public`, {
      headers: apiKey ? { Authorization: `Bearer ${apiKey}` } : {},
    })
    if (!resp.ok) {
      return
    }
    const data = (await resp.json()) as {
      system_prompt?: unknown
      temperature?: unknown
    }

    if (
        read(KEYS.systemPrompt) == null &&
        typeof data.system_prompt === 'string' &&
        data.system_prompt.length > 0
    ) {
      write(KEYS.systemPrompt, data.system_prompt)
      useSettings.setState({ systemPrompt: data.system_prompt })
    }

    if (
        read(KEYS.temperature) == null &&
        typeof data.temperature === 'number' &&
        Number.isFinite(data.temperature) &&
        data.temperature >= 0 &&
        data.temperature <= 2
    ) {
      write(KEYS.temperature, String(data.temperature))
      useSettings.setState({ temperature: data.temperature })
    }
  } catch {
    // сервер недоступен — оставляем локальные дефолты
  }
}