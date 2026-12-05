Вот пошаговая инструкция, как это сделать через терминал.

### Шаг 1. Остановить сервис
Выполните команду:
```bash
sudo systemctl stop deepseek-ollama-api
```
*(Проверить, что он остановился, можно командой `sudo systemctl status deepseek-ollama-api` — там будет написано `inactive (dead)`).*

### Шаг 2. Отредактировать конфигурацию
Откройте файл конфигурации текстовым редактором (например, `nano`):
```bash
sudo nano /var/JavaProject/DeepseekToOllamaAPI/config.json
```

Найдите строку с параметром `"model"` и измените её на нужную вам модель.
Например, было:
```json
  "model": "hf.co/ornith-ai/Ornith-1.5-35B-A3B-GGUF:latest",
```
Стало:
```json
  "model": "deepseek-r1:8b",
```
*(Убедитесь, что эта модель действительно скачана в Ollama. Посмотреть список скачанных: `ollama list`)*.

**Как сохранить в `nano`:**
1. Нажмите `Ctrl + O` (сохранить).
2. Нажмите `Enter` (подтвердить имя файла).
3. Нажмите `Ctrl + X` (выйти).

### Шаг 3. Запустить сервис снова
```bash
sudo systemctl start deepseek-ollama-api
```


sudo systemctl stop deepseek-ollama-api
sudo systemctl start deepseek-ollama-api


watch -n 1 nvidia-smi


---

### Шаг 4. Проверить, что модель применилась
Чтобы убедиться, что сервер поднялся и подхватил новую модель, посмотрите логи запуска:
```bash
sudo journalctl -u deepseek-ollama-api -n 20 --no-pager | grep -i "selected model"
```

Вы должны увидеть строку вроде:
`[Main] selected model: deepseek-r1:8b`

---

### 💡 Более короткий вариант (одной командой)
Если вам так удобнее, шаги 1 и 3 можно объединить. Вместо `stop` и `start` можно использовать `restart`:

```bash
# 1. Меняем конфиг
sudo nano /var/JavaProject/DeepseekToOllamaAPI/config.json

# 2. Перезапускаем сервис (он сам остановится и запустится заново)
sudo systemctl restart deepseek-ollama-api

# 3. Смотрим логи
sudo journalctl -u deepseek-ollama-api -n 20 --no-pager
```