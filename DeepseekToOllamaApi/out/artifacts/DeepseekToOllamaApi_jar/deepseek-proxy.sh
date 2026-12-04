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