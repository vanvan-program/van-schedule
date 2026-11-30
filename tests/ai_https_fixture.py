"""Loopback-only provider for AssistantFlowTest. Requires the cryptography package.

Start this with python tests/ai_https_fixture.py and note its port and base64 CA.
Use adb reverse tcp:PORT tcp:PORT. Open the host app's AI extension page, then
pass -e fixturePort PORT -e fixtureCa CA to the test instrumentation runner.
"""
import base64
from datetime import date, datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import ipaddress
import json
import re
from pathlib import Path
import ssl
import sys
from tempfile import TemporaryDirectory

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.x509.oid import NameOID


class Provider(BaseHTTPRequestHandler):
    def do_POST(self):
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if self.path != "/v1/chat/completions" or not 0 < length < 100000:
                raise ValueError("unexpected request path or size")
            body = json.loads(self.rfile.read(length))
            if self.headers.get("Authorization") != "Bearer fixture-only-key" or body["model"] != "fixture-model":
                raise ValueError("unexpected authorization or model")
            prompt = body["messages"][1]["content"]
            system = body["messages"][0]["content"]
            reference = re.search(r"今天是 (\d{4}-\d{2}-\d{2})", system)
            today = date.fromisoformat(reference[1]) if reference else None
            if prompt == "question-alone":
                result = "仅收到问题"
            elif prompt.startswith("question-with-agenda\n") and "课表时区" in prompt and "星期" in prompt:
                result = "已收到七天摘要"
            elif prompt == "Biology on Tuesday, periods 1-2, weeks 1-12, room A101":
                result = json.dumps({"rows": [{"name": "Biology", "day": 2, "startSection": 1,
                                              "endSection": 2, "weeks": "1-12", "place": "A101"}]})
            elif prompt == "move-test" and today:
                result = json.dumps(dict(course="高数", sourceDate=str(today + timedelta(days=1)),
                    targetDate=str(today + timedelta(days=2)), sourcePeriod="morning", targetPeriod="afternoon"))
            elif prompt == "study-test" and today:
                result = json.dumps(dict(subject="数据库", deadlineDate=str(today + timedelta(days=5)), count=3, minutes=45))
            elif "B204" in prompt and "homework" in prompt.lower() and today:
                result = json.dumps({"events": [
                    dict(kind="考试", title="Algorithms", details="Chapters 1–3", date=str(today + timedelta(days=2)), time="09:00", place="B204"),
                    dict(kind="作业", title="Homework", details="Upload report", date="", time="", place="")]})
            else:
                raise ValueError("unexpected disclosure or missing input")
        except (ValueError, TypeError, KeyError, IndexError):
            self.send_error(400)
            return
        payload = json.dumps({"choices": [{"message": {"content": result}}]}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)


def main():
    now = datetime.now(timezone.utc)
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "localhost")])
    cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(key.public_key())
            .serial_number(x509.random_serial_number()).not_valid_before(now - timedelta(days=1))
            .not_valid_after(now + timedelta(days=1))
            .add_extension(x509.BasicConstraints(ca=True, path_length=None), critical=True)
            .add_extension(x509.SubjectAlternativeName([x509.DNSName("localhost"),
                           x509.IPAddress(ipaddress.ip_address("127.0.0.1"))]), critical=False)
            .sign(key, hashes.SHA256()))
    with TemporaryDirectory() as directory, ThreadingHTTPServer(("127.0.0.1", 0), Provider) as server:
        folder = Path(directory)
        (folder / "key.pem").write_bytes(key.private_bytes(serialization.Encoding.PEM,
                                        serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
        (folder / "cert.pem").write_bytes(cert.public_bytes(serialization.Encoding.PEM))
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.load_cert_chain(folder / "cert.pem", folder / "key.pem")
        server.socket = context.wrap_socket(server.socket, server_side=True)
        state = json.dumps({"port": server.server_port,
                            "ca": base64.b64encode(cert.public_bytes(serialization.Encoding.DER)).decode()})
        if len(sys.argv) == 2:
            Path(sys.argv[1]).write_text(state, encoding="utf-8")
        print(state, flush=True)
        server.serve_forever()


if __name__ == "__main__":
    main()
