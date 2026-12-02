# Guia técnico do serviço de notificações

Siga o [guia de execução na raiz](../README.md#como-executar-localmente) para subir PostgreSQL, RabbitMQ e Mailpit, depois iniciar o gateway e o núcleo em terminais separados. O Flyway aplica as migrações e o Hibernate valida o esquema na inicialização.

## API

| Processo | Método e caminho | Resultado |
| --- | --- | --- |
| Gateway | `POST /requests` | HTTP 202 com `requestId`, `Location` para consulta e estado registrado |
| Gateway | `GET /requests/{id}` | HTTP 200 com o estado do pedido e, quando disponível, o ID e o estado do envio |
| Núcleo | `GET /notifications/{id}` | HTTP 200 com status, tentativas, datas e motivo de falha do envio |

Envie um UUID no cabeçalho `Idempotency-Key`. Um corpo inválido ou um UUID malformado recebe HTTP 400. Corpo HTTP acima de 32 KiB recebe 413. Consultas de IDs desconhecidos recebem 404. Se a chave já estiver associada a outro conteúdo, o gateway retorna 409. Quando a publicação fica sem confirmação, ele retorna 503. Repetir com a mesma chave e o mesmo conteúdo preserva a identidade do pedido.

O campo `source` identifica o sistema consumidor. O campo `message` contém o texto pronto. Para `EMAIL`, informe um único endereço em `recipient` e um `subject` de uma linha. Para `TELEGRAM`, use um ID numérico de chat em `recipient`. O núcleo valida essas regras ao consumir o pedido. [Swagger do gateway](http://127.0.0.1:8081/swagger-ui/index.html) · [Swagger do núcleo](http://127.0.0.1:8080/swagger-ui/index.html)

| `requestStatus` | Significado |
| --- | --- |
| `RECEIVED` | O gateway registrou a chave e a confirmação da fila ainda está pendente |
| `QUEUED` | O RabbitMQ aceitou o pedido na fila de entrada |
| `ACCEPTED` | A notificação foi encaminhada para envio. Consulte `deliveryStatus` para acompanhar a entrega |
| `REJECTED` | O núcleo rejeitou o conteúdo ou o canal solicitado |
| `FAILED` | O processamento do pedido terminou sem confirmação. Se houver um `notificationId`, o estado do envio ajuda a avaliar uma entrega tardia |

### Enviar pelo Telegram

Preencha `TELEGRAM_BOT_TOKEN` no `.env` e reinicie o núcleo com as variáveis carregadas. Inicie uma conversa com o bot ou adicione-o a um grupo de teste. Substitua `-1234` pelo ID numérico desse chat.

```bash
REQUEST_ID=$(python3 -c 'import uuid; print(uuid.uuid4())')
curl -i http://127.0.0.1:8081/requests \
  -H "Idempotency-Key: $REQUEST_ID" \
  -H 'Content-Type: application/json' \
  -d '{"source":"telegram-demo","channel":"TELEGRAM","recipient":"-1234","message":"Confirmação de agendamento."}'
```

Consulte o registro pelo `requestId`. Com o token vazio, o núcleo marca pedidos de Telegram como `REJECTED` e continua processando e-mails.

```bash
curl -i "http://127.0.0.1:8081/requests/$REQUEST_ID"
```

## Mensageria e recuperação

A fila `notifications.intake.queue` é a entrada para novos pedidos. O gateway publica o pedido completo nela. O núcleo consome a mensagem, valida o conteúdo e grava a notificação junto ao vínculo com o `requestId`. A transação termina antes da publicação na fila de envio. Se a publicação falhar ou ficar sem confirmação, uma nova tentativa reaproveita o mesmo `notificationId`. O consumidor de entrada faz até três tentativas por entrega para falhas transitórias. Ao rejeitar uma mensagem, o RabbitMQ usa `notifications.intake.dlx` para encaminhá-la à DLQ `notifications.intake.dlq`.

Um produtor AMQP pode publicar diretamente na exchange padrão com a routing key `notifications.intake.queue`, conteúdo `application/json` e modo de entrega persistente. Gere um UUID por pedido e mantenha-o em reentregas do mesmo conteúdo. O limite da mensagem de entrada é 64 KiB. O formato é este.

```json
{
  "requestId": "0d490a98-be0e-4604-821c-0717d2c3915e",
  "notification": {
    "source": "biblioteca-demo",
    "channel": "EMAIL",
    "recipient": "leitor@example.com",
    "subject": "Lembrete",
    "message": "Seu empréstimo vence hoje."
  }
}
```

A fila de envio `notifications.queue` recebe só o `notificationId`. Seu consumidor recupera os dados do PostgreSQL e confirma entregas bem-sucedidas e repetidas. Falhas definitivas, IDs desconhecidos e erros de processamento seguem pela exchange `notifications.dlx` para `notifications.dlq`.

O Retry do provedor faz até três chamadas no total para falhas transitórias. Para o Telegram, um intervalo solicitado de até dois segundos é respeitado. Intervalos maiores encerram a tentativa de entrega. O status `SENT` indica aceitação pelo provedor.

Para inspecionar a DLQ com a aplicação em execução, acesse a página da fila `notifications.queue` no painel do RabbitMQ. Use **Publish message** com a propriedade `content_type` definida como `application/json` e o corpo abaixo. O UUID de teste deve ser desconhecido no banco. Na fila `notifications.dlq`, inspecione o payload e o cabeçalho `x-death` com motivo `rejected`. [Painel do RabbitMQ](http://127.0.0.1:15672)

```json
{"notificationId":"cc1f0665-ad29-4b64-82ba-be04bff025f8"}
```

A persistência e a publicação são operações independentes. Uma interrupção durante `PROCESSING` pode exigir recuperação manual. A reivindicação do estado no banco reduz duplicações, com possibilidade de reentrega pelo broker. A API está configurada para demonstração local em loopback e aceita solicitações sem autenticação.

O perfil de desenvolvimento `core-demo` continua consumindo do RabbitMQ na entrada e usa um executor em memória para o envio. A execução padrão usa RabbitMQ nas duas etapas.

## Variáveis de ambiente

| Variável | Padrão | Uso |
| --- | --- | --- |
| `POSTGRES_HOST` | `127.0.0.1` | Host do PostgreSQL |
| `POSTGRES_PORT` | `5432` | Porta local do PostgreSQL |
| `POSTGRES_DB` | `notifications` | Banco de dados |
| `POSTGRES_USER` | `notifications` | Usuário do banco |
| `POSTGRES_PASSWORD` | Definida no `.env` | Senha do banco |
| `RABBITMQ_HOST` | `127.0.0.1` | Host do broker |
| `RABBITMQ_PORT` | `5672` | Porta AMQP local |
| `RABBITMQ_MANAGEMENT_PORT` | `15672` | Porta local do painel |
| `RABBITMQ_USER` | `notifications` | Usuário do broker e do painel |
| `RABBITMQ_PASSWORD` | `change-me-local` | Senha local do broker e do painel |
| `SPRING_RABBITMQ_VIRTUALHOST` | `/` | Virtual host do broker |
| `NOTIFICATION_GATEWAY_PORT` | `8081` | Porta HTTP do processo com perfil `gateway` |
| `NOTIFICATION_INTAKE_QUEUE` | `notifications.intake.queue` | Fila de entrada |
| `NOTIFICATION_INTAKE_DEAD_LETTER_EXCHANGE` | `notifications.intake.dlx` | Exchange de pedidos rejeitados |
| `NOTIFICATION_INTAKE_DEAD_LETTER_QUEUE` | `notifications.intake.dlq` | Fila de pedidos rejeitados |
| `NOTIFICATION_QUEUE` | `notifications.queue` | Fila de envio |
| `NOTIFICATION_DEAD_LETTER_EXCHANGE` | `notifications.dlx` | Exchange de mensagens rejeitadas |
| `NOTIFICATION_DEAD_LETTER_QUEUE` | `notifications.dlq` | Fila de mensagens rejeitadas |
| `NOTIFICATION_PUBLISH_CONFIRM_TIMEOUT_MS` | `5000` | Tempo de espera pela confirmação |
| `NOTIFICATION_FROM` | `notifications@example.com` | Remetente de e-mail |
| `SMTP_HOST` | `localhost` | Host SMTP |
| `SMTP_PORT` | `1025` | Porta SMTP |
| `SMTP_USERNAME`, `SMTP_PASSWORD` | Vazias | Credenciais do servidor SMTP |
| `SMTP_AUTH` | `false` | Autenticação SMTP |
| `SMTP_STARTTLS` | `false` | Exigência de STARTTLS |
| `TELEGRAM_BOT_TOKEN` | Vazio | Token do bot |
| `TELEGRAM_API_URL` | `https://api.telegram.org` | URL do provedor do Telegram |
| `TELEGRAM_TIMEOUT_MS` | `5000` | Tempo limite das chamadas ao Telegram |

As credenciais de inicialização do PostgreSQL e do RabbitMQ valem na criação dos respectivos volumes. Mantenha o `.env` fora do Git e use credenciais específicas para cada ambiente. [Modelo de configuração local](../.env.example)

## Testes

Dentro de `notificator.service/`, execute `./mvnw test` para a suíte unitária. Para incluir os testes com infraestrutura, suba PostgreSQL, RabbitMQ e Mailpit como descrito no guia de execução. Da raiz, carregue o `.env` e execute a suíte com as variáveis abaixo.

```bash
set -a
. ./.env
set +a
cd notificator.service
RUN_POSTGRES_TESTS=true RUN_RABBITMQ_TESTS=true \
  SMTP_HOST=127.0.0.1 SMTP_PORT=1025 SMTP_USERNAME= SMTP_PASSWORD= \
  SMTP_AUTH=false SMTP_STARTTLS=false NOTIFICATION_FROM=notifications@example.com \
  ./mvnw clean verify
```

A suíte usa PostgreSQL, RabbitMQ e SMTP locais e um simulador HTTP para o Telegram. Ela verifica enfileiramento com o núcleo desligado, envio quando ele volta, reentrega com o mesmo ID, recuperação de publicação sem rota e encaminhamento para as duas DLQs. A confirmação em um chat real segue o roteiro de envio pelo Telegram acima.
