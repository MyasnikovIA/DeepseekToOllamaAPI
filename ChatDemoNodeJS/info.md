

apiOrigin = 'https://api.deepseek.com',


```angular2html
    export const useSettings = create<Settings>(() => ({
        apiKey: read(KEYS.apiKey) || 'local-dev',   // ← изменение
        locale: initialLocale(),
        location: initialLocation(),
        themePreference: initialThemePreference(),
        ttsVoice: initialTtsVoice(),
        thinking: read(KEYS.thinking) === 'true',
        search: read(KEYS.search) === 'true',
        siderCollapsed: read(KEYS.siderCollapsed) === 'true',
    }))

```
