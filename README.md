# Serviço de Notificações

O serviço envia notificações por e-mail e Telegram. O RabbitMQ recebe os pedidos numa fila, e o microserviço os processa de forma assíncrona. O PostgreSQL guarda a notificação, seu estado e o número de tentativas. Para a demonstração, o Postman ou o Insomnia envia uma requisição HTTP à API de gerenciamento do RabbitMQ.

```text
Cliente → RabbitMQ → microserviço → SMTP ou Telegram
                                      ↕
                                  PostgreSQL
```

## 1. Preparar o ambiente

Tenha o Docker com Docker Compose e um cliente HTTP, como Postman ou Insomnia. Para rodar os testes pelo terminal, use também Java 21. O Maven Wrapper já vem no projeto.

A partir da raiz do repositório, entre na pasta do serviço e crie o `.env` a partir do modelo. O comando preserva um `.env` que já exista.

```bash
cd notificator.service
test -f .env || cp .env-example .env
```

**Para enviar e-mails reais com o Gmail**, edite estas variáveis no `.env` do módulo. Use o e-mail completo da conta remetente e gere uma senha de app para essa conta, com a verificação em duas etapas ativada. [Ajuda do Google sobre senhas de app](https://support.google.com/mail/answer/185833)

```dotenv
SMTP_HOST=smtp.gmail.com
SMTP_PORT=587
SMTP_USERNAME=remetente@gmail.com
SMTP_PASSWORD=SUA_SENHA_DE_APP
SMTP_AUTH=true
SMTP_STARTTLS=true
NOTIFICATION_FROM=remetente@gmail.com
```

**Para testar com o Mailpit**, configure o SMTP para apontar para o container que recebe os e-mails de teste.

```dotenv
SMTP_HOST=mailpit
SMTP_PORT=1025
SMTP_USERNAME=
SMTP_PASSWORD=
SMTP_AUTH=false
SMTP_STARTTLS=false
NOTIFICATION_FROM=notifications@example.com
```

## 2. Subir o microserviço

Na pasta `notificator.service`, copie o bloco abaixo. Se estiver usando o Mailpit, rode `docker compose up -d mailpit` antes.

```bash
docker compose up -d --wait postgres rabbitmq
docker compose up -d --build --no-deps notificator
docker compose ps
```

O `--wait` espera o PostgreSQL e o RabbitMQ ficarem prontos. Em seguida, o Compose compila a imagem e inicia o `notificator` usando os serviços já iniciados. Na primeira execução, o Flyway prepara as tabelas do PostgreSQL.

O `notificator` deve aparecer com status `Up`. No painel do RabbitMQ, em **Queues and Streams**, confirme que a aplicação criou a fila `notifications.intake.queue`. [Painel do RabbitMQ](http://localhost:15672)

## 3. Enviar uma notificação pelo Postman ou Insomnia

Crie uma requisição com o método **POST** e a URL abaixo. Esse endereço publica a mensagem no RabbitMQ, que a encaminha para a fila de entrada.

```text
http://localhost:15672/api/exchanges/%2F/amq.default/publish
```

1. Em **Auth** ou **Authorization**, selecione **Basic Auth**. Preencha o usuário e a senha com `RABBITMQ_USER` e `RABBITMQ_PASSWORD` do `.env`.
2. Em **Body**, selecione **JSON**. No Postman, escolha **raw → JSON**. O cliente define o cabeçalho HTTP `Content-Type: application/json`.
3. Cole o corpo abaixo. Se estiver usando Gmail, coloque o endereço que deve receber o e-mail em `recipient`, dentro de `payload`.

```json
{
  "properties": {
    "content_type": "application/json",
    "delivery_mode": 2
  },
  "routing_key": "notifications.intake.queue",
  "payload_encoding": "string",
  "payload": "{\"requestId\":\"0d490a98-be0e-4604-821c-0717d2c3915e\",\"notification\":{\"source\":\"biblioteca-demo\",\"channel\":\"EMAIL\",\"recipient\":\"leitor@example.com\",\"subject\":\"Teste de notificação\",\"message\":\"Seu empréstimo vence hoje.\"}}"
}
```

Use um UUID novo em `requestId` a cada novo pedido. No Linux, gere um com `cat /proc/sys/kernel/random/uuid`. No Postman, você também pode usar `{{$guid}}`. Para testar duplicidade, reenvie o mesmo conteúdo com o mesmo UUID fixo.

Clique em **Send**. A resposta `{"routed":true}` confirma que o RabbitMQ encaminhou o pedido para a fila. O microserviço consome a mensagem e envia o e-mail em seguida. Para confirmar a entrega, procure o assunto **Teste de notificação** na caixa de entrada do destinatário ou no Mailpit, conforme a configuração escolhida. [Caixa de entrada do Mailpit](http://localhost:8025)

Para demonstrar reuso, envie outro pedido com um UUID novo, `source` igual a `agendamento-demo` e uma mensagem de confirmação de consulta. Os dois pedidos usam a mesma fila e o mesmo serviço.

## 4. Demonstrar o retry no RabbitMQ

Retry é uma nova tentativa automática após uma falha temporária. Nesta demonstração, o microserviço vai tentar enviar um e-mail com o servidor SMTP indisponível. Faça este passo depois de demonstrar o envio normal, com PostgreSQL e RabbitMQ ligados.

Na pasta `notificator.service`, rode o bloco. Ele para o serviço normal e inicia um container temporário com a imagem já compilada. O endereço SMTP configurado para esse container vale só durante a demonstração.

```bash
docker compose stop notificator
docker compose run --rm -d --no-deps --name notificator-retry-demo \
  -e SMTP_HOST=127.0.0.1 -e SMTP_PORT=1025 notificator
```

1. Envie outro pedido de e-mail pelo Postman ou Insomnia, com um `requestId` novo e seu próprio endereço em `recipient`.
2. No RabbitMQ, clique em **Queues and Streams → `notifications.retry.15m.queue`**. Abra **Overview** e acompanhe **Ready**. Depois de alguns segundos, o contador deve aumentar em **1**, indicando que o pedido está esperando na fila. [Primeira fila de retry](http://localhost:15672/#/queues/%2F/notifications.retry.15m.queue)
3. Explique que o microserviço registrou `RETRY_WAIT` no PostgreSQL. Após **15 minutos**, o RabbitMQ devolve o pedido para `notifications.queue`, a fila de envio. Se a nova tentativa também falhar temporariamente, o serviço encaminha o pedido à fila de **1 hora**. A próxima espera é de **4 horas**. Se todas as tentativas falharem, a mensagem vai para `notifications.dlq`, a fila de falhas.

Depois da demonstração, volte à configuração normal.

```bash
docker stop notificator-retry-demo
docker compose start notificator
```

O pedido de teste continua na fila de retry. Quando o prazo acabar, o serviço poderá enviá-lo pelo SMTP configurado no `.env`.

## 5. Parar o ambiente

Quando terminar de usar a aplicação, rode estes comandos na pasta `notificator.service`.

```bash
docker compose stop
docker compose ps -a
```

O primeiro comando para todos os containers do módulo e preserva os dados. O segundo mostra o status deles. Os containers parados aparecem como `Exited`.

## Estrutura do projeto

```text
.
├── README.md                         # Roteiro de execução e demonstração
├── compose.yaml                      # PostgreSQL e RabbitMQ para execução pela raiz
└── notificator.service/              # Módulo Java do microserviço
    ├── README.md                     # Contrato AMQP e guia técnico
    ├── compose.yaml                  # Ambiente completo usado neste roteiro
    ├── Dockerfile                    # Compila o código e gera a imagem Docker
    ├── pom.xml                       # Dependências e configuração da compilação
    ├── .mvn/                         # Configuração do Maven Wrapper
    ├── .env-example                  # Modelo de configuração local
    └── src/
        ├── main/
        │   ├── java/com/reusable/notificator/service/
        │   │   ├── Application.java  # Ponto de entrada do Spring Boot
        │   │   └── notification/
        │   │       ├── application/  # Validação, processamento e decisão de retry
        │   │       ├── infrastructure/  # RabbitMQ, persistência e envios
        │   │       └── model/        # Canal, conteúdo e status da notificação
        │   └── resources/
        │       ├── application.yaml  # Configuração do Spring Boot
        │       └── db/migration/     # Migrações SQL executadas pelo Flyway
        └── test/java/                # Testes unitários e de integração
```

O guia técnico detalha a publicação direta via AMQP, o envio pelo Telegram e a suíte completa de testes. [Guia técnico do módulo](notificator.service/README.md)
