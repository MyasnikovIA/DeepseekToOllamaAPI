http://192.168.131.221:8082





------
cordis.patch.yml

# Your patch layer for this dsh profile, applied after every bundle layer:
# a top-level YAML array of loader patch entries (id-targeted config
# overrides, disables, and insert lists; `!!js` expressions allowed).
- id: agent-default-model
  name: "@deepseek-ai/dsh-agent-default-model"
  config:
    provider: deepseek-account
    model: deepseek-v4-pro
    reasoningEffort: low
- id: ui-settings-account
  name: "@deepseek-ai/dsh-client-ui-settings-account"
  config:
    version: 1
    step: done
    purpose: development
    process: detailed
    completion: completed
    usage: detailed
    developerTools: true
- id: ui-chat
  name: "@deepseek-ai/dsh-client-ui-chat"
  config:
    transcriptView: detailed
    performanceUsage: detailed
- id: ui-settings
  name: "@deepseek-ai/dsh-client-ui-settings"
  config:
    enabled: true
- id: llm-deepseek
  name: "@deepseek-ai/dsh-llm-deepseek-api-key"
  config:
    baseURL: http://127.0.0.1:8082
- id: llm-pi-ai
  name: "@deepseek-ai/dsh-llm-pi-ai"
  config:
    providers:
      local-ollama:
        displayName: local-ollama
        apiKeyEnv: LOCAL_OLLAMA_API_KEY
        api: openai-completions
        baseURL: http://127.0.0.1:8082/
        models:
          - id: ishumilin/deepseek-r1-coder-tools:8b
            name: ishumilin/deepseek-r1-coder-tools:8b
----------------------------------------------------------------------------------------------------------------------------------




Правильная настройка HermesDeepseek
--------------------------------------------------------------------------------------------------------------
# Your patch layer for this dsh profile, applied after every bundle layer:
# a top-level YAML array of loader patch entries (id-targeted config
# overrides, disables, and insert lists; `!!js` expressions allowed).

# ─────────────────────────────────────────────────────────────────────
#  Default model for new agents
# ─────────────────────────────────────────────────────────────────────
- id: agent-default-model
  name: "@deepseek-ai/dsh-agent-default-model"
  config:
    provider: local-ollama
    model: ishumilin/deepseek-r1-coder-tools:8b

# ─────────────────────────────────────────────────────────────────────
#  UI
# ─────────────────────────────────────────────────────────────────────
- id: ui-settings-account
  name: "@deepseek-ai/dsh-client-ui-settings-account"
  config:
    version: 1
    step: done
    purpose: development
    process: detailed
    completion: completed
    usage: detailed
    developerTools: true

- id: ui-chat
  name: "@deepseek-ai/dsh-client-ui-chat"
  config:
    transcriptView: detailed
    performanceUsage: detailed

- id: ui-settings
  name: "@deepseek-ai/dsh-client-ui-settings"
  config:
    enabled: true

# ─────────────────────────────────────────────────────────────────────
#  Official DeepSeek provider — now points at the local Anthropic proxy.
#  Path MUST end with `/anthropic` because the SDK appends `/v1/messages`.
#    https://api.deepseek.com/anthropic + /v1/messages
#  becomes
#    http://127.0.0.1:8082/anthropic + /v1/messages
# ─────────────────────────────────────────────────────────────────────
- id: llm-deepseek
  name: "@deepseek-ai/dsh-llm-deepseek-api-key"
  config:
    baseURL: http://127.0.0.1:8082/anthropic
    models: []

# ─────────────────────────────────────────────────────────────────────
#  Custom provider `local-ollama` — also goes through the local proxy.
#  Protocol is `anthropic-messages` (matches AnthropicMessagesHandler).
# ─────────────────────────────────────────────────────────────────────
- id: llm-pi-ai
  name: "@deepseek-ai/dsh-llm-pi-ai"
  config:
    providers:
      local-ollama:
        displayName: local-ollama
        api: anthropic-messages
        apiKey: sk-dummy-local
        baseURL: http://127.0.0.1:8082/anthropic
        models:
          - id: ishumilin/deepseek-r1-coder-tools:8b
            name: ishumilin/deepseek-r1-coder-tools:8b
        apiKeyEnv: LOCAL_OLLAMA_API_KEY
-----------------------------
# Your patch layer for this dsh profile, applied after every bundle layer:
# a top-level YAML array of loader patch entries (id-targeted config
# overrides, disables, and insert lists; `!!js` expressions allowed).

# ─────────────────────────────────────────────────────────────────────
#  Default model for new agents
# ─────────────────────────────────────────────────────────────────────
- id: agent-default-model
  name: "@deepseek-ai/dsh-agent-default-model"
  config:
    provider: ollama
    model: qwen3-vl:8b

# ─────────────────────────────────────────────────────────────────────
#  UI
# ─────────────────────────────────────────────────────────────────────
- id: ui-settings-account
  name: "@deepseek-ai/dsh-client-ui-settings-account"
  config:
    version: 1
    step: done
    purpose: development
    process: detailed
    completion: completed
    usage: detailed
    developerTools: true

- id: ui-chat
  name: "@deepseek-ai/dsh-client-ui-chat"
  config:
    transcriptView: detailed
    performanceUsage: detailed

- id: ui-settings
  name: "@deepseek-ai/dsh-client-ui-settings"
  config:
    enabled: true

# ─────────────────────────────────────────────────────────────────────
#  Official DeepSeek provider — now points at the local Anthropic proxy.
# ─────────────────────────────────────────────────────────────────────
- id: llm-deepseek
  name: "@deepseek-ai/dsh-llm-deepseek-api-key"
  config:
    baseURL: http://127.0.0.1:8082/anthropic

# ─────────────────────────────────────────────────────────────────────
#  Custom provider `ollama` — MUST use anthropic-messages protocol
#  because the Java proxy implements `/anthropic/v1/messages`.
#  The SDK appends `/v1/messages` to baseURL automatically.
# ─────────────────────────────────────────────────────────────────────
- id: llm-pi-ai
  name: "@deepseek-ai/dsh-llm-pi-ai"
  config:
    providers:
      ollama:
        displayName: Ollama
        apiKeyEnv: OLLAMA_API_KEY
        api: openai-completions
        baseURL: http://127.0.0.1:8082
        models:
          - id: gemma4:12b
            name: gemma4:12b
          - id: qwen3-coder:30b
            name: qwen3-coder:30b
          - id: deepseek-r1:14b
            name: deepseek-r1:14b
          - id: ishumilin/deepseek-r1-coder-tools:8b
            name: ishumilin/deepseek-r1-coder-tools:8b
          - id: qwen3-vl:8b
            name: qwen3-vl:8b
          - id: gpt-oss:20b
            name: gpt-oss:20b
          - id: deepseek-r1:8b
            name: deepseek-r1:8b
          - id: qwen3.5:4b
            name: qwen3.5:4b

-----------------------------