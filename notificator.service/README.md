# Guia técnico do serviço de notificações

O [roteiro no README principal](../README.md) mostra como configurar Gmail ou Mailpit, subir o Compose, enviar pelo Postman ou Insomnia e demonstrar o retry no painel do RabbitMQ. Na inicialização, o Flyway aplica as migrações e o Hibernate valida o esquema.

Os sistemas consumidores publicam pedidos via AMQP na fila de entrada. Para testes manuais, um cliente HTTP pode publicar pela API de gerenciamento do RabbitMQ. O serviço consome a fila de entrada, valida e persiste o pedido, e publica o ID persistido na fila de entrega.

## Contrato de entrada AMQP

Publique na exchange padrão sem nome (`""`) usando como routing key o nome configurado em `NOTIFICATION_INTAKE_QUEUE`. Defina o conteúdo como `application/json` e a entrega como persistente. Gere um UUID em `requestId` para cada pedido lógico e reutilize-o ao repetir a publicação do mesmo conteúdo; uma chave já associada a outro conteúdo é rejeitada. O limite do corpo é 64 KiB.

Exemplo de payload:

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

O campo `source` identifica o sistema consumidor e `message` contém o texto pronto. Para `EMAIL`, informe um único endereço em `recipient` e um `subject` de uma linha. Para `TELEGRAM`, use um ID numérico de chat em `recipient`. O consumidor valida esses campos antes de persistir e encaminhar o pedido.

Para enviar pelo Telegram, configure `TELEGRAM_BOT_TOKEN`, inicie uma conversa com o bot ou adicione-o a um grupo de teste e publique um pedido com `channel` igual a `TELEGRAM` e o ID numérico do chat em `recipient`. Com o token vazio, o pedido é registrado como rejeitado.

## Mensageria e recuperação

A fila `notifications.intake.queue` é a entrada para novos pedidos. O consumidor persiste o pedido junto ao vínculo com o `requestId` antes de confirmar a mensagem. Depois, publica o `notificationId` persistido na fila de entrega. Se essa publicação falhar ou ficar sem confirmação, a reentrega da mensagem de entrada reaproveita o mesmo ID. O consumidor de entrada faz até três tentativas por entrega para falhas transitórias. Mensagens rejeitadas seguem pela exchange `notifications.intake.dlx` para a DLQ `notifications.intake.dlq`.

A fila de envio `notifications.queue` recebe o `notificationId` e um contador interno de retry. Seu consumidor recupera os dados do PostgreSQL e confirma entregas bem-sucedidas e repetidas. O serviço declara as filas de entrada e entrega, as respectivas DLQs e três filas de retry duráveis: `notifications.retry.15m.queue`, `notifications.retry.1h.queue` e `notifications.retry.4h.queue`. Cada retry queue usa TTL e dead-letter para devolver a mensagem à fila `notifications.queue`.

Em uma falha transitória, o serviço grava o contador no PostgreSQL e publica a mensagem na primeira fila de retry; ao retornar e falhar de novo, progride para a segunda e depois para a terceira. Se o envio falhar após a mensagem voltar da terceira fila, o registro fica `FAILED` e a mensagem é rejeitada para a DLQ `notifications.dlq`. Falhas definitivas também vão diretamente à DLQ. O envio para uma fila de retry só é confirmado depois de uma confirmação do RabbitMQ; se a publicação falhar, a mensagem original é reencaminhada para nova tentativa. O Retry local do provedor ainda faz até três chamadas no total por processamento para falhas transitórias; para o Telegram, um intervalo solicitado de até dois segundos é respeitado. O status `SENT` indica aceitação pelo provedor.

Para inspecionar a DLQ com a aplicação em execução, acesse a página da fila `notifications.queue` no painel do RabbitMQ. Use **Publish message** com a propriedade `content_type` definida como `application/json` e o corpo abaixo. O UUID de teste deve ser desconhecido no banco. Na fila `notifications.dlq`, inspecione o payload e o cabeçalho `x-death` com motivo `rejected`. [Painel do RabbitMQ](http://127.0.0.1:15672)

```json
{"notificationId":"cc1f0665-ad29-4b64-82ba-be04bff025f8"}
```

A persistência e a publicação são operações independentes. Uma interrupção durante `PROCESSING` pode exigir recuperação manual. A reivindicação do estado no banco reduz duplicações, com possibilidade de reentrega pelo broker. Não há endpoint HTTP para consultar o estado; os dados de pedido e entrega ficam no PostgreSQL e as mensagens rejeitadas ficam nas respectivas DLQs.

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
| `NOTIFICATION_INTAKE_QUEUE` | `notifications.intake.queue` | Fila de entrada |
| `NOTIFICATION_INTAKE_DEAD_LETTER_EXCHANGE` | `notifications.intake.dlx` | Exchange de pedidos rejeitados |
| `NOTIFICATION_INTAKE_DEAD_LETTER_QUEUE` | `notifications.intake.dlq` | Fila de pedidos rejeitados |
| `NOTIFICATION_QUEUE` | `notifications.queue` | Fila de envio |
| `NOTIFICATION_DEAD_LETTER_EXCHANGE` | `notifications.dlx` | Exchange de mensagens rejeitadas |
| `NOTIFICATION_DEAD_LETTER_QUEUE` | `notifications.dlq` | Fila de mensagens rejeitadas |
| `NOTIFICATION_RETRY_RETURN_EXCHANGE` | `notifications.retry.return` | Exchange que devolve retries à fila de entrega |
| `NOTIFICATION_RETRY_FIRST_QUEUE` | `notifications.retry.15m.queue` | Primeira fila de retry |
| `NOTIFICATION_RETRY_FIRST_DURATION` | `PT15M` | TTL da primeira fila (15 minutos) |
| `NOTIFICATION_RETRY_SECOND_QUEUE` | `notifications.retry.1h.queue` | Segunda fila de retry |
| `NOTIFICATION_RETRY_SECOND_DURATION` | `PT1H` | TTL da segunda fila (1 hora) |
| `NOTIFICATION_RETRY_THIRD_QUEUE` | `notifications.retry.4h.queue` | Terceira fila de retry |
| `NOTIFICATION_RETRY_THIRD_DURATION` | `PT4H` | TTL da terceira fila (4 horas) |
| `NOTIFICATION_PUBLISH_CONFIRM_TIMEOUT_MS` | `5000` | Tempo de espera pela confirmação |
| `NOTIFICATION_FROM` | `notifications@example.com` | Remetente de e-mail |
| `SMTP_HOST` | `localhost` | Host SMTP. Use `mailpit` para acessá-lo de dentro do Compose |
| `SMTP_PORT` | `1025` | Porta SMTP |
| `SMTP_USERNAME`, `SMTP_PASSWORD` | Vazias | Credenciais do servidor SMTP |
| `SMTP_AUTH` | `false` | Autenticação SMTP |
| `SMTP_STARTTLS` | `false` | Exigência de STARTTLS |
| `MAILPIT_WEB_PORT` | `8025` | Porta local da interface de e-mail de desenvolvimento |
| `TELEGRAM_BOT_TOKEN` | Vazio | Token do bot |
| `TELEGRAM_API_URL` | `https://api.telegram.org` | URL do provedor do Telegram |
| `TELEGRAM_TIMEOUT_MS` | `5000` | Tempo limite das chamadas ao Telegram |

As credenciais de inicialização do PostgreSQL e do RabbitMQ valem na criação dos respectivos volumes. Mantenha o `.env` fora do Git e use credenciais específicas para cada ambiente; `.env-example` contém valores apenas para desenvolvimento local.

## Testes

Na pasta `notificator.service`, execute `./mvnw test` para rodar os testes sem infraestrutura externa. Para rodar a suíte completa, inicie o PostgreSQL, o RabbitMQ e o Mailpit. O comando publica a porta SMTP do Mailpit em `1025`, inclusive quando o `.env` está configurado para o Gmail.

```bash
SMTP_PORT=1025 docker compose up -d --wait postgres rabbitmq mailpit

(
  set -a
  source ./.env
  set +a
  RUN_POSTGRES_TESTS=true RUN_RABBITMQ_TESTS=true \
    SMTP_HOST=127.0.0.1 SMTP_PORT=1025 SMTP_USERNAME= SMTP_PASSWORD= \
    SMTP_AUTH=false SMTP_STARTTLS=false NOTIFICATION_FROM=notifications@example.com \
    ./mvnw clean verify
)
```

A suíte usa PostgreSQL, RabbitMQ e SMTP locais, além de um simulador HTTP apenas para o provedor Telegram. Os testes de integração publicam os pedidos diretamente via AMQP e verificam persistência, reentrega com o mesmo ID, publicação sem rota e encaminhamento para as duas DLQs. A confirmação em um chat real segue o roteiro de envio pelo Telegram acima.
