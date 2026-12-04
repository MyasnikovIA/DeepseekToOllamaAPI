# Автозапуск `DeepseekToOllamaApi.jar` на Linux Mint (systemd)

Ниже — один скрипт-обёртка `deepseek-proxy.sh` с подкомандами `install / start / stop / restart / status / logs / uninstall`. Использует **системный** systemd-сервис (`/etc/systemd/system/…`), поэтому запускается после загрузки без логина пользователя. Подразумевается `sudo` для операций установки/удаления.

---

## Скрипт `deepseek-proxy.sh`

Сохрани, например, в `/usr/local/bin/deepseek-proxy.sh`, сделай исполняемым: `chmod +x /usr/local/bin/deepseek-proxy.sh`.

```bash
#!/usr/bin/env bash
#
# Управление автозапуском DeepseekToOllamaApi.jar (systemd).
#
#   deepseek-proxy.sh install [путь-к-jar] [путь-к-config.json]
#   deepseek-proxy.sh start | stop | restart | status | logs
#   deepseek-proxy.sh uninstall
#
# По умолчанию:
#   JAR_PATH    = /opt/deepseek-ollama-api/DeepseekToOllamaApi.jar
#   SERVICE     = deepseek-ollama-api
#   RUN_USER    = пользователь, под которым работает сервис (по умолчанию SUDO_USER)
#   CONFIG_PATH = необязательный явный путь к config.json (передаётся в jar)
#
set -euo pipefail

SERVICE_NAME="deepseek-ollama-api"
SERVICE_FILE="/etc/systemd/system/${SERVICE_NAME}.service"
DEFAULT_JAR="/opt/deepseek-ollama-api/DeepseekToOllamaApi.jar"

# Значения можно переопределить переменными окружения:
JAR_PATH="${JAR_PATH:-$DEFAULT_JAR}"
CONFIG_PATH="${CONFIG_PATH:-}"            # пусто = искать config.json рядом с jar
RUN_USER="${RUN_USER:-${SUDO_USER:-$USER}}"

need_root() {
  if [[ $EUID -ne 0 ]]; then
    echo "Нужны права root. Запусти: sudo $0 $*" >&2
    exit 1
  fi
}

resolve_java() {
  local j
  j="$(command -v java || true)"
  if [[ -z "$j" ]]; then
    echo "java не найден в PATH. Установи JDK: sudo apt install openjdk-21-jre" >&2
    exit 1
  fi
  # В systemd PATH минимальный — всегда используем абсолютный путь.
  readlink -f "$j"
}

write_unit() {
  local java_bin exec_args work_dir
  java_bin="$(resolve_java)"

  if [[ ! -f "$JAR_PATH" ]]; then
    echo "JAR не найден: $JAR_PATH" >&2
    echo "Укажи путь явно: sudo $0 install /path/to/DeepseekToOllamaApi.jar [config.json]" >&2
    exit 1
  fi
  JAR_PATH="$(readlink -f "$JAR_PATH")"
  work_dir="$(dirname "$JAR_PATH")"

  # Опциональный явный путь к config.json
  exec_args="-Dfile.encoding=UTF-8 -jar ${JAR_PATH}"
  if [[ -n "${CONFIG_PATH}" ]]; then
    CONFIG_PATH="$(readlink -f "$CONFIG_PATH")"
    exec_args="${exec_args} ${CONFIG_PATH}"
  fi

  cat > "$SERVICE_FILE" <<UNIT
[Unit]
Description=DeepSeek (Anthropic API) → Ollama proxy
Documentation=file://${work_dir}/README.md
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
User=${RUN_USER}
Group=${RUN_USER}
WorkingDirectory=${work_dir}
ExecStart=${java_bin} ${exec_args}
Restart=on-failure
RestartSec=5
# SIGTERM (143) считаем нормальным завершением при stop/restart
SuccessExitStatus=143
# В логах journald будет и stdout, и stderr
StandardOutput=journal
StandardError=journal

[Install]
WantedBy=multi-user.target
UNIT

  echo "==> Создан unit: $SERVICE_FILE"
  echo "    User:            $RUN_USER"
  echo "    WorkingDirectory:$work_dir"
  echo "    ExecStart:       $java_bin ${exec_args}"
}

cmd_install() {
  need_root "$@"
  if [[ $# -ge 1 && -n "${1:-}" ]]; then JAR_PATH="$1"; fi
  if [[ $# -ge 2 && -n "${2:-}" ]]; then CONFIG_PATH="$2"; fi

  write_unit
  systemctl daemon-reload
  systemctl enable --now "${SERVICE_NAME}"
  echo
  echo "==> Автозапуск установлен и сервис запущен."
  systemctl --no-pager --full status "${SERVICE_NAME}" || true
  echo
  echo "Логи: journalctl -u ${SERVICE_NAME} -f"
}

cmd_start()      { need_root "$@"; systemctl start "${SERVICE_NAME}"; echo "started"; }
cmd_stop()       { need_root "$@"; systemctl stop  "${SERVICE_NAME}"; echo "stopped"; }
cmd_restart()    { need_root "$@"; systemctl restart "${SERVICE_NAME}"; echo "restarted"; }
cmd_status()     { systemctl --no-pager --full status "${SERVICE_NAME}" || true; }
cmd_logs()       { journalctl -u "${SERVICE_NAME}" -f --no-pager; }

cmd_uninstall() {
  need_root "$@"
  if systemctl list-unit-files "${SERVICE_NAME}.service" >/dev/null 2>&1; then
    systemctl stop  "${SERVICE_NAME}"  || true
    systemctl disable "${SERVICE_NAME}" || true
  fi
  if [[ -f "$SERVICE_FILE" ]]; then
    rm -f "$SERVICE_FILE"
    systemctl daemon-reload
    systemctl reset-failed "${SERVICE_NAME}" 2>/dev/null || true
  fi
  echo "==> Автозапуск удалён (JAR и config.json не тронуты)."
}

case "${1:-}" in
  install)   shift; cmd_install   "$@" ;;
  start)     shift; cmd_start     "$@" ;;
  stop)      shift; cmd_stop      "$@" ;;
  restart)   shift; cmd_restart   "$@" ;;
  status)    shift; cmd_status    "$@" ;;
  logs)      shift; cmd_logs      "$@" ;;
  uninstall) shift; cmd_uninstall "$@" ;;
  *)
    cat <<USAGE
Использование:
  $0 install [путь-к-jar] [путь-к-config.json]
  $0 start | stop | restart | status | logs
  $0 uninstall

Примеры:
  sudo $0 install /opt/deepseek-ollama-api/DeepseekToOllamaApi.jar
  sudo $0 install /home/me/app/DeepseekToOllamaApi.jar /etc/deepseek/config.json
  sudo $0 status
  sudo $0 logs
  sudo $0 uninstall
USAGE
    exit 1
    ;;
esac
```

---

## Команды

### 1. Установить автозапуск

```bash
# JAR и config.json рядом (по умолчанию в /opt/deepseek-ollama-api/)
sudo /usr/local/bin/deepseek-proxy.sh install /opt/deepseek-ollama-api/DeepseekToOllamaApi.jar

# JAR и явный config.json
sudo /usr/local/bin/deepseek-proxy.sh install \
    /home/user/MyProject/DeepseekToOllamaApi.jar \
    /etc/deepseek/config.json
```

Что делает:
- создаёт `/etc/systemd/system/deepseek-ollama-api.service`;
- `systemctl daemon-reload`;
- `systemctl enable --now deepseek-ollama-api` — сервис сразу запускается и включается в автозагрузку;
- печатает статус.

### 2. Запуск / остановка / рестарт

```bash
sudo /usr/local/bin/deepseek-proxy.sh start
sudo /usr/local/bin/deepseek-proxy.sh stop
sudo /usr/local/bin/deepseek-proxy.sh restart
```

### 3. Статус и логи

```bash
sudo /usr/local/bin/deepseek-proxy.sh status
sudo /usr/local/bin/deepseek-proxy.sh logs      # journalctl -u deepseek-ollama-api -f
```

### 4. Удалить автозапуск

```bash
sudo /usr/local/bin/deepseek-proxy.sh uninstall
```

Что делает:
- `systemctl stop` + `disable`;
- удаляет `/etc/systemd/system/deepseek-ollama-api.service`;
- `daemon-reload` + `reset-failed`.

JAR и `config.json` **не удаляются** — при повторной установке они будут использованы снова.

---

## Важные детали

1. **`config.json` ищется рядом с JAR** — поэтому `WorkingDirectory` в unit'е выставлен в каталог JAR. Если хочешь положить `config.json` в другое место — передай его вторым аргументом `install`, тогда в `ExecStart` попадёт явный путь (`java -jar ... /etc/deepseek/config.json`), и `AppConfig` прочитает его как `-Dconfig`-эквивалент (через `args[0]`).

2. **Права на запись в `config.json`**. При первом запуске, если файла нет, `AppConfig` создаст его в `WorkingDirectory` (рядом с JAR). Убедись, что `User=${RUN_USER}` имеет право писать в этот каталог. Проще всего:
   ```bash
   sudo mkdir -p /opt/deepseek-ollama-api
   sudo cp DeepseekToOllamaApi.jar config.json /opt/deepseek-ollama-api/
   sudo chown -R "$USER":"$USER" /opt/deepseek-ollama-api
   ```
   Тогда в сервисе `User=${SUDO_USER}` и запись в `config.json` разрешена.

3. **Порт 8082**. Если занят — поменяй `port` в `config.json` до `install`. Проверить занятость:
   ```bash
   ss -ltnp 'sport = :8082'
   ```

4. **`Restart=on-failure` + `SuccessExitStatus=143`**. При `systemctl stop` процесс получает `SIGTERM` → JVM завершается с кодом `143`, это нормальное завершение, сервис не пытается рестартовать.

5. **`loginctl enable-linger` не нужен** — сервис системный (`WantedBy=multi-user.target`), стартует после `network-online.target` без участия пользователя.

6. **Проверить автозагрузку без перезагрузки системы**:
   ```bash
   sudo systemctl disable --now deepseek-ollama-api
   sudo systemctl enable  --now deepseek-ollama-api
   sudo systemctl is-enabled deepseek-ollama-api   # → enabled
   sudo systemctl is-active  deepseek-ollama-api   # → active
   ```

7. **Логи при старте** (первый запуск создаёт `config.json`):
   ```
   sudo journalctl -u deepseek-ollama-api -n 50 --no-pager
   # [Config] файл не найден — создан по умолчанию: /opt/deepseek-ollama-api/config.json
   # [Config] loaded: /opt/deepseek-ollama-api/config.json
   # [Config] inline_extensions: не задано — используются значения по умолчанию (…)
   # [Main] listen:  http://127.0.0.1:8082
   # [Main] ready
   ```

8. **Проверка порта**:
   ```bash
   curl -s http://127.0.0.1:8082/models
   # {"object":"list","data":[{"id":"deepseek-r1:8b",...}]}
   ```

---

## Альтернатива: пользовательский сервис (без sudo)

Если не хочется трогать `/etc`, замени в скрипте:

- `SERVICE_FILE="$HOME/.config/systemd/user/${SERVICE_NAME}.service"`
- команды `systemctl --user …` вместо `systemctl …`
- убери `User=`/`Group=` из unit'а
- добавь `loginctl enable-linger "$USER"` — иначе сервис остановится при выходе из сессии.

Системный вариант, приведённый выше, проще и надёжнее — рекомендую его.