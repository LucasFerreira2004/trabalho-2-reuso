# Guia técnico do serviço de notificações

Siga o [guia de execução na raiz](../README.md#como-executar-localmente) para subir PostgreSQL e RabbitMQ com Docker Compose, iniciar o SMTP de teste e executar o serviço com Java 21 e Maven Wrapper. Na inicialização, o Flyway aplica as migrações e o Hibernate valida o esquema.

## API

| Método | Caminho | Resultado |
| --- | --- | --- |
| POST | `/notifications` | HTTP 202 com `id` e status inicial `PENDING` após confirmação e roteamento pelo RabbitMQ |
| GET | `/notifications/{id}` | HTTP 200 com status, tentativas, datas e motivo de falha quando aplicável |

Uma entrada inválida recebe HTTP 400. Um UUID válido sem registro recebe 404. Uma falha conhecida de publicação recebe 503 e registra `FAILED` no banco com zero tentativas de envio. Quando a confirmação fica inconclusiva, a API também responde 503 e preserva o estado registrado, pois o broker pode ter aceitado a mensagem.

O campo `source` identifica o sistema consumidor. O campo `message` contém o texto pronto. Para `EMAIL`, informe um único endereço em `recipient` e um `subject` de uma linha. Para `TELEGRAM`, use um ID numérico de chat em `recipient` e inclua o conteúdo em `message`. [Swagger UI](http://127.0.0.1:8080/swagger-ui/index.html) · [OpenAPI JSON](http://127.0.0.1:8080/v3/api-docs)

### Enviar pelo Telegram

Preencha `TELEGRAM_BOT_TOKEN` no `.env` e reinicie a aplicação com as variáveis carregadas. Inicie uma conversa com o bot ou adicione-o a um grupo de teste. Substitua `-1234` pelo ID numérico desse chat.

```bash
curl -i http://127.0.0.1:8080/notifications \
  -H 'Content-Type: application/json' \
  -d '{"source":"telegram-demo","channel":"TELEGRAM","recipient":"-1234","message":"Confirmação de agendamento."}'
```

Copie o `id` devolvido e consulte o status até `SENT` ou `FAILED`. Com o token vazio, solicitações para Telegram recebem 503 e e-mail continua disponível.

```bash
ID='cole-o-id-aqui'
curl -i "http://127.0.0.1:8080/notifications/$ID"
```

## Mensageria e recuperação

O publisher envia uma mensagem JSON persistente com apenas `notificationId` para `notifications.queue`, por meio da exchange padrão. O consumidor recupera os dados do PostgreSQL e confirma entregas bem-sucedidas e repetidas. Falhas definitivas, IDs desconhecidos e erros de processamento são rejeitados sem requeue e seguem pela exchange `notifications.dlx` para a fila durável `notifications.dlq`.

O Retry do provedor faz até três chamadas no total para falhas transitórias. Para o Telegram, um intervalo solicitado de até dois segundos é respeitado. Intervalos maiores encerram a tentativa de entrega. O status `SENT` indica aceitação pelo provedor.

Para inspecionar a DLQ com a aplicação em execução, acesse a página da fila `notifications.queue` no painel do RabbitMQ. Use **Publish message** com a propriedade `content_type` definida como `application/json` e o corpo abaixo. O UUID de teste deve ser desconhecido no banco. Na fila `notifications.dlq`, inspecione o payload e o cabeçalho `x-death` com motivo `rejected`. [Painel do RabbitMQ](http://127.0.0.1:15672)

```json
{"notificationId":"cc1f0665-ad29-4b64-82ba-be04bff025f8"}
```

A persistência e a publicação são operações independentes. Uma interrupção durante `PROCESSING` pode exigir recuperação manual. A reivindicação do estado no banco reduz duplicações, com possibilidade de reentrega pelo broker. A API está configurada para demonstração local em loopback e aceita solicitações sem autenticação.

O perfil de desenvolvimento `core-demo` usa um executor em memória e desativa o consumidor AMQP. A execução padrão usa RabbitMQ.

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
| `NOTIFICATION_QUEUE` | `notifications.queue` | Fila principal |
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

A suíte de integração usa PostgreSQL, RabbitMQ e SMTP locais, com um simulador HTTP para o Telegram. Ela verifica aceitação e consulta pela API, redelivery sem envio duplicado, publicação sem rota e rejeição definitiva com registro de `FAILED` e mensagem na DLQ. A confirmação em um chat real segue o roteiro de envio pelo Telegram acima.
