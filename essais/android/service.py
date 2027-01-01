"""Faux service indépendant et observables du banc Android."""
from contextlib import contextmanager
from email import policy
from email.parser import BytesParser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import socket
import ssl
import threading
from urllib.parse import urlsplit


JETON = "14|jeton-invente-m3b"
MOT_DE_PASSE = "secret-invente"
FICHIER = bytes(range(256)) * 171


class Etat:
    def __init__(self):
        self.droit = True
        self.coupure = False
        self.expiree = False
        self.entrees = []
        self.photo = None
        self.tardif = threading.Event()
        self.interrompu = threading.Event()
        self.reprise = threading.Event()
        self.reprise.set()

    def session(self):
        return {
            "jeton": JETON,
            "personne": {"identifiant": "Mina"},
            "chemins": ["/port"],
            "menu": [
                {"chemin": "/port", "titre": "Port", "actions": ["modifier"] if self.droit else []},
                {"chemin": "/reserve", "titre": "Réserve", "actions": ["modifier"]},
            ],
        }


class Requete(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def handle(self):
        try:
            super().handle()
        except ConnectionResetError:
            pass

    def log_message(self, *_):
        pass

    def repondre(self, code, corps=b"", media="application/json", **entetes):
        if not isinstance(corps, bytes):
            corps = json.dumps(corps).encode()
        self.send_response(code)
        self.send_header("Content-Type", media)
        self.send_header("Content-Length", str(len(corps)))
        for cle, valeur in entetes.items():
            self.send_header(cle.replace("_", "-"), valeur)
        self.end_headers()
        try:
            self.wfile.write(corps)
        except (BrokenPipeError, ConnectionResetError, ssl.SSLError):
            pass

    def lire(self):
        if self.headers.get("Transfer-Encoding") != "chunked":
            taille = int(self.headers.get("Content-Length", "0"))
            assert taille <= 12 * 1024 * 1024
            return self.rfile.read(taille)
        corps = bytearray()
        while True:
            taille = int(self.rfile.readline(80).strip(), 16)
            if taille == 0:
                assert self.rfile.readline(80) == b"\r\n"
                return bytes(corps)
            assert taille + len(corps) <= 12 * 1024 * 1024
            corps.extend(self.rfile.read(taille))
            assert self.rfile.read(2) == b"\r\n"

    def traiter(self):
        etat = self.server.etat
        chemin = urlsplit(self.path).path
        methode = self.command
        assert self.headers.get_all("Accept-Language") == ["fr"], (methode, chemin)
        if chemin == "/politique":
            etat.entrees.append((methode, chemin, None))
            return self.repondre(204)
        if (methode, chemin) == ("POST", "/sessions"):
            etat.entrees.append((methode, chemin, None))
            assert json.loads(self.lire()) == {"identifiant": "Mina", "mot_de_passe": MOT_DE_PASSE}
            etat.expiree = False
            return self.repondre(200, etat.session())
        assert self.headers["Authorization"] == f"Bearer {JETON}"
        if chemin == "/ordre":
            ordre = json.loads(self.lire())["id"]
            etat.entrees.append((methode, chemin, ordre))
            attente = {"tardif": etat.tardif, "interrompu": etat.interrompu}.get(ordre)
            if attente:
                assert attente.wait(20)
            if ordre in ("refuse", "interdit"):
                return self.repondre(403, {"message": "Refus inventé"})
            return self.repondre(204)
        etat.entrees.append((methode, chemin, None))
        if chemin == "/sessions":
            assert methode == "DELETE"
            return self.repondre(204)
        if chemin == "/session-courante":
            assert etat.reprise.wait(20)
            profil = etat.session()
            del profil["jeton"]
            return self.repondre(401) if etat.expiree else self.repondre(200, profil)
        if chemin == "/navires":
            if etat.coupure:
                self.close_connection = True
                self.connection.shutdown(socket.SHUT_RDWR)
                return
            return self.repondre(401) if etat.expiree else self.repondre(200, {"navires": []})
        if chemin == "/preuve":
            corps = self.lire()
            entete = f"Content-Type: {self.headers['Content-Type']}\r\n\r\n"
            message = BytesParser(policy=policy.default).parsebytes(entete.encode() + corps)
            partie, = list(message.iter_parts())
            assert partie.get_param("name", header="content-disposition") == "fichier"
            assert partie.get_filename() == "photo-m3b.png"
            assert partie.get_content_type() == "image/png"
            etat.photo = partie.get_payload(decode=True)
            return self.repondre(204)
        if chemin == "/edition":
            return self.repondre(200, FICHIER, "application/pdf",
                                 Content_Disposition='attachment; filename="edition-m3b.pdf"')
        raise AssertionError(chemin)

    do_GET = do_POST = do_DELETE = traiter


@contextmanager
def servir(etat, certificat: Path = None, cle: Path = None):
    with ThreadingHTTPServer(("127.0.0.1", 0), Requete) as serveur:
        serveur.etat = etat
        if certificat:
            tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            tls.load_cert_chain(certificat, cle)
            serveur.socket = tls.wrap_socket(serveur.socket, server_side=True)
        fil = threading.Thread(target=serveur.serve_forever, daemon=True)
        fil.start()
        try:
            yield serveur.server_port
        finally:
            serveur.shutdown()
            fil.join(timeout=3)
