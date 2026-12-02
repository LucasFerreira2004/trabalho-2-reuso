# Serviço de Notificações

Serviço reutilizável para enviar notificações por e-mail e Telegram. Cada pedido passa primeiro pela fila de entrada do RabbitMQ. O núcleo valida a solicitação, grava a notificação no PostgreSQL e publica o ID na fila de envio. Os clientes HTTP usam um gateway para publicar e consultar pedidos.

## Estrutura do projeto

O código fica em `notificator.service/`. O mesmo artefato roda em dois processos. O perfil padrão inicia o núcleo e o perfil `gateway` inicia a entrada HTTP. Os pacotes abaixo fazem parte do módulo `notification`.

| Pacote | Responsabilidade |
| --- | --- |
| `api` | Endpoints HTTP de solicitação e consulta |
| `application` | Validação e aceitação da solicitação, processamento e seleção do canal |
| `model` | Tipos compartilhados para canal, status e conteúdo |
| `infrastructure` | Persistência, mensageria, provedores de envio e política de Retry |

O enunciado e as decisões do projeto ficam em `docs/`. [Escopo e plano de desenvolvimento](docs/Notify-Service-Escopo-Reduzido.md)

## Como executar localmente

Você precisa de Java 21 e Docker com Docker Compose. O Maven Wrapper já vem no repositório.

Na raiz, crie o arquivo `.env` a partir do modelo, confira as credenciais locais de PostgreSQL e RabbitMQ e inicie os dois serviços.

```bash
test -f .env || cp .env.example .env
docker compose up -d --wait
```

Inicie o Mailpit para receber os e-mails da demonstração.

```bash
docker run -d --rm --name notification-mailpit \
  -p 127.0.0.1:1025:1025 -p 127.0.0.1:8025:8025 \
  axllent/mailpit
```

Em um terminal, carregue as variáveis a partir da raiz e inicie o gateway na porta `8081`.

```bash
set -a
. ./.env
set +a
cd notificator.service
./mvnw spring-boot:run -Dspring-boot.run.profiles=gateway
```

Em outro terminal, carregue as variáveis a partir da raiz e inicie o núcleo na porta `8080`. Os ajustes abaixo direcionam o SMTP da demonstração ao Mailpit.

```bash
set -a
. ./.env
set +a
cd notificator.service
SMTP_HOST=127.0.0.1 SMTP_PORT=1025 SMTP_USERNAME= SMTP_PASSWORD= \
  SMTP_AUTH=false SMTP_STARTTLS=false NOTIFICATION_FROM=notifications@example.com \
  ./mvnw spring-boot:run
```

## Enviar e consultar uma notificação

Gere um UUID para o pedido. Reutilize o mesmo UUID e o mesmo conteúdo se precisar repetir a solicitação.

```bash
REQUEST_ID=$(python3 -c 'import uuid; print(uuid.uuid4())')
curl -i http://127.0.0.1:8081/requests \
  -H "Idempotency-Key: $REQUEST_ID" \
  -H 'Content-Type: application/json' \
  -d '{"source":"biblioteca-demo","channel":"EMAIL","recipient":"leitor@example.com","subject":"Lembrete de devolução","message":"Seu empréstimo vence hoje."}'
```

O gateway retorna HTTP 202 depois que o RabbitMQ confirma a publicação e o roteamento para a fila de entrada. Consulte pelo `requestId` e acompanhe `requestStatus` e `deliveryStatus`.

```bash
curl -i "http://127.0.0.1:8081/requests/$REQUEST_ID"
```

Quando a resposta tiver um `notificationId`, o núcleo também permite consultar o envio em `GET /notifications/{id}` na porta `8080`. [Caixa de entrada do Mailpit](http://127.0.0.1:8025) · [Swagger do gateway](http://127.0.0.1:8081/swagger-ui/index.html) · [Swagger do núcleo](http://127.0.0.1:8080/swagger-ui/index.html)

### Demonstrar reuso

Na raiz do projeto, execute os dois exemplos com o gateway e o núcleo em execução. O primeiro usa Python 3 e o segundo usa Node.js 18 ou posterior. Cada um envia seu conteúdo e consulta o pedido no mesmo gateway.

```bash
python3 examples/agendamento.py paciente@example.com 'quinta-feira às 14h'
node examples/biblioteca.mjs leitor@example.com 'Dom Casmurro' 'amanhã às 18h'
```

Os exemplos usam `http://127.0.0.1:8081` por padrão. Para outra instância, defina `NOTIFICATION_API_URL`. Para repetir o mesmo pedido, forneça o UUID impresso pelo script em `NOTIFICATION_REQUEST_ID` e mantenha os mesmos argumentos.

O guia técnico detalha a publicação direta no RabbitMQ, o envio pelo Telegram, a inspeção das DLQs e os testes de integração. [Guia técnico do módulo](notificator.service/README.md)
