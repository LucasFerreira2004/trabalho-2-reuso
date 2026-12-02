import { randomUUID } from "node:crypto";
import { setTimeout as sleep } from "node:timers/promises";

const baseUrl = (process.env.NOTIFICATION_API_URL || "http://127.0.0.1:8081").replace(/\/+$/, "");

async function callApi(path, expectedStatus, options = {}) {
  const response = await fetch(`${baseUrl}${path}`, { ...options, signal: AbortSignal.timeout(12000) });
  if (response.status !== expectedStatus) {
    throw new Error(`API retornou HTTP ${response.status}. ${await response.text()}`);
  }
  return response.json();
}

async function main() {
  const [, , email, livro, prazo] = process.argv;
  if (!email || !livro || !prazo) {
    console.error('Uso: node examples/biblioteca.mjs email "título do livro" "prazo"');
    return 1;
  }

  const requestId = process.env.NOTIFICATION_REQUEST_ID || randomUUID();
  console.log(`ID da solicitação de biblioteca ${requestId}.`);
  const accepted = await callApi("/requests", 202, {
    method: "POST",
    headers: { "Content-Type": "application/json", "Idempotency-Key": requestId },
    body: JSON.stringify({
      source: "biblioteca-demo",
      channel: "EMAIL",
      recipient: email,
      subject: "Lembrete de devolução",
      message: `O prazo para devolver ${livro} é ${prazo}.`,
    }),
  });
  console.log(`Lembrete recebido com estado ${accepted.requestStatus}.`);

  const deadline = Date.now() + 20000;
  while (Date.now() < deadline) {
    const details = await callApi(`/requests/${requestId}`, 200);
    if (["REJECTED", "FAILED"].includes(details.requestStatus) || ["SENT", "FAILED"].includes(details.deliveryStatus)) {
      console.log(JSON.stringify(details));
      return details.deliveryStatus === "SENT" ? 0 : 1;
    }
    await sleep(500);
  }
  throw new Error(`Tempo limite aguardando o status final de ${requestId}.`);
}

try {
  process.exitCode = await main();
} catch (error) {
  console.error(`Falha no exemplo de biblioteca. ${error.message}`);
  process.exitCode = 1;
}
