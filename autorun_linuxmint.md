
```
cd /var/JavaProject/DeepseekToOllamaAPI/out/artifacts/DeepseekToOllamaApi_jar
sudo bash ./deepseek-proxy.sh install \
/var/JavaProject/DeepseekToOllamaAPI/out/artifacts/DeepseekToOllamaApi_jar/DeepseekToOllamaApi.jar \
/var/JavaProject/DeepseekToOllamaAPI/config.json
```

```
sudo bash ./deepseek-proxy.sh status
sudo bash ./deepseek-proxy.sh logs
```


ткрываем порт:
```
sudo ufw allow 8082/tcp
sudo ufw status verbose
```


Узнать какая модель запущена:
```
sudo journalctl -u deepseek-ollama-api -n 50 --no-pager | grep -i "selected model"
```

# 1. Узнать модель и что сервис жив
curl http://www.smwrap.ru:8082/models

# 2. Слать любые запросы в Ollama от вашего имени
curl -X POST http://www.smwrap.ru:8082/anthropic/v1/messages \
-H 'x-api-key: any' -H 'Content-Type: application/json' \
-d '{"messages":[{"role":"user","content":"..."}],"stream":true}'

# 3. Загружать файлы (до 20 МиБ, память процесса)
curl -X POST http://www.smwrap.ru:8082/anthropic/v1/files \
-H 'x-api-key: any' -F 'file=@big.pdf'

# 4. Удалять чужие файлы по id
curl -X DELETE http://www.smwrap.ru:8082/anthropic/v1/files/file-<id> \
-H 'x-api-key: any'

curl -m 5 http://www.smwrap.ru:8082/models

