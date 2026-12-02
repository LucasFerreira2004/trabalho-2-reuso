import argparse
import json
import os
import sys
import time
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen
from uuid import uuid4


def call_api(url, expected_status, payload=None, request_id=None):
    request = Request(url)
    if payload is not None:
        request = Request(url, data=json.dumps(payload).encode("utf-8"),
                          headers={"Content-Type": "application/json", "Idempotency-Key": request_id}, method="POST")

    with urlopen(request, timeout=12) as response:
        if response.status != expected_status:
            raise RuntimeError(f"Resposta inesperada da API (HTTP {response.status}).")
        return json.load(response)


def main():
    parser = argparse.ArgumentParser(description="Envia uma confirmação de agendamento.")
    parser.add_argument("email", help="Endereço que recebe a confirmação")
    parser.add_argument("horario", help="Data e hora a incluir na mensagem")
    args = parser.parse_args()

    url = os.environ.get("NOTIFICATION_API_URL", "http://127.0.0.1:8081").rstrip("/")
    request_id = os.environ.get("NOTIFICATION_REQUEST_ID") or str(uuid4())
    print(f"ID da solicitação de agendamento {request_id}.", flush=True)
    try:
        accepted = call_api(f"{url}/requests", 202, {
            "source": "agendamento-demo",
            "channel": "EMAIL",
            "recipient": args.email,
            "subject": "Agendamento confirmado",
            "message": f"Seu atendimento está agendado para {args.horario}.",
        }, request_id)
        print(f"Agendamento recebido com estado {accepted['requestStatus']}.")

        deadline = time.monotonic() + 20
        while time.monotonic() < deadline:
            details = call_api(f"{url}/requests/{request_id}", 200)
            if details["requestStatus"] in ("REJECTED", "FAILED") or details["deliveryStatus"] in ("SENT", "FAILED"):
                print(json.dumps(details, ensure_ascii=False))
                return 0 if details["deliveryStatus"] == "SENT" else 1
            time.sleep(0.5)
        raise RuntimeError(f"Tempo limite aguardando o status final de {request_id}.")
    except HTTPError as error:
        detail = error.read().decode("utf-8", errors="replace")
        print(f"API retornou HTTP {error.code}. {detail}", file=sys.stderr)
    except (URLError, TimeoutError, RuntimeError, ValueError, KeyError) as error:
        print(f"Falha no exemplo de agendamento. {error}", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(main())
